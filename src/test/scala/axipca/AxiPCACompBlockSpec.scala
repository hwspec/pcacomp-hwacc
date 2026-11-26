// SPDX-License-Identifier: BSD-3-Clause
// Copyright (c) 2025, UChicago Argonne, LLC.
// Main author: Kazutomo Yoshii <kazutomo@anl.gov>. See LICENSE in project root.
package axipca

import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec
import garageworks._
import garageworks.AxiModuleParamsHelper._
import pca.{PCAConfig, PCAConfigPresets, PCATestData}

class AxiPCACompBlockSpec extends AnyFlatSpec with ChiselSim {
  val const1 = 0xdeadbeefL
  val const2 = getGitHash

  // A register wider than one 32-bit AXI-Lite word is exposed as a
  // multi-word region at base, base+4, base+8, ...; word 0 holds the LSBs.
  def writeWide(bfm: Axi4Lite32BFM[AxiPCACompBlock], base: Long, value: BigInt, nwords: Int): Unit = {
    val mask32 = (BigInt(1) << 32) - 1
    for (i <- 0 until nwords) {
      bfm.writeVal(base, (value >> (i * 32)) & mask32, offset = i * 4)
    }
  }

  def readWide(bfm: Axi4Lite32BFM[AxiPCACompBlock], base: Long, nwords: Int): BigInt = {
    var value = BigInt(0)
    for (i <- 0 until nwords) {
      value |= bfm.readVal(base, offset = i * 4) << (i * 32)
    }
    value
  }

  def loadIEM(bfm: Axi4Lite32BFM[AxiPCACompBlock], p: PCABlockModuleParams,
              td: PCATestData, cfg: PCAConfig, blockid: Int, niemwords: Int): Unit = {
    for (rowid <- 0 until cfg.h) {
      for (encid <- 0 until cfg.m) {
        bfm.writeVal(p.iem_rowid_w, rowid)
        bfm.writeVal(p.iem_pos_w, encid)
        val data = td.getPerEncBlockRow2Bits(encid, blockid, rowid)
        writeWide(bfm, p.iem_data_w, data, niemwords)
        bfm.writeVal(p.iem_commit_w, 1)
      }
    }
  }

  def verifyIEM(bfm: Axi4Lite32BFM[AxiPCACompBlock], p: PCABlockModuleParams,
                td: PCATestData, cfg: PCAConfig, blockid: Int, niemwords: Int): Unit = {
    bfm.writeVal(p.iem_verifymode_w, 1)
    for (rowid <- 0 until cfg.h) {
      for (encid <- 0 until cfg.m) {
        bfm.writeVal(p.iem_rowid_w, rowid)
        bfm.writeVal(p.iem_pos_w, encid)
        val ref = td.getPerEncBlockRow2Bits(encid, blockid, rowid)
        val got = readWide(bfm, p.iem_verify_r, niemwords)
        assert(got == ref, s"failed to verify IEM: rowid=$rowid encid=$encid dut=$got ref=$ref")
      }
    }
    bfm.writeVal(p.iem_verifymode_w, 0)
  }

  def commitRow(bfm: Axi4Lite32BFM[AxiPCACompBlock], p: PCABlockModuleParams,
                td: PCATestData, cfg: PCAConfig, blockid: Int, rowid: Int, nwordsperrow: Int): Unit = {
    val indata = td.blockvec(blockid)(rowid)
    val packed = td.convArray2BigInt(indata, cfg.pxbw)
    writeWide(bfm, p.fillup_w, packed, nwordsperrow)
    bfm.writeVal(p.commit_w, rowid)
  }

  def startFeedAndDrain(bfm: Axi4Lite32BFM[AxiPCACompBlock], p: PCABlockModuleParams): BigInt = {
    bfm.writeVal(p.start_feed_w, 1)
    var drained = false
    while (!drained) {
      if (bfm.readVal(p.drained_r) > 0) drained = true
    }
    bfm.readVal(p.feed_stall_cycles_r)
  }

  def testAxiPCACompBlock(cfg: PCAConfig, td: PCATestData, blockid: Int): Unit = {
    val p = checkParamEnv(
      // inqsize must hold every row of a frame: this test stages and commits
      // all cfg.h rows before start_feed_w, with no backpressure.
      PCABlockModuleParams.default(const1 = const1, const2 = const2,
        cfg = cfg, blockid = blockid, inqsize = cfg.h, outqsize = 4, drain_cycles = 16),
      "PCABLOCK_MODULE_PARAMS")

    simulate(new AxiPCACompBlock(p, debugprint = true)) { dut =>
      val bfm = new Axi4Lite32BFM[AxiPCACompBlock](dut)
      bfm.initMaster()

      bfm.expectVal(p.const1_r, const1)
      bfm.expectVal(p.const2_r, const2)

      loadIEM(bfm, p, td, cfg, blockid, dut.niemwords)
      verifyIEM(bfm, p, td, cfg, blockid, dut.niemwords)

      for (rowid <- 0 until cfg.h) {
        commitRow(bfm, p, td, cfg, blockid, rowid, dut.nwordsperrow)
      }
      bfm.expectVal(p.inq_cnt_r, cfg.h)

      val feedStallCycles = startFeedAndDrain(bfm, p)
      // the feed path has no backpressure back from the dut, so the only
      // Feeding cycle that doesn't dequeue a row is the one that finds the
      // queue empty and moves to Draining -- always exactly 1, independent
      // of cfg.h or inqsize.
      assert(feedStallCycles == 1, s"feed stall cycles=$feedStallCycles, expected 1")

      bfm.expectVal(p.outq_cnt_r, 1)
      val res = readWide(bfm, p.outq_r, dut.nwordsperout)
      val resarray = td.convBigInt2Array(res, dut.redbw, cfg.m)
      bfm.expectVal(p.outq_cnt_r, 0)

      assert(resarray.sameElements(td.blockref(blockid)),
        s"dut=${resarray.mkString(" ")} ref=${td.blockref(blockid).mkString(" ")}")
    }
  }

  "AxiPCACompBlock with small config" should "pass" in {
    val cfg = PCAConfigPresets.small
    val td = new PCATestData(cfg)
    td.printInfo()
    testAxiPCACompBlock(cfg, td, blockid = 0)
  }

  // These configs need iemdata/iemdataverify (width*encbw bits) and/or the
  // output entry (m*redbw bits) spread across several 32-bit words -- the
  // case this file's width-limitation fix (multi-word iem_data_w/iem_verify_r
  // /outq_r regions) exists for. Previously only `small` could elaborate.
  "AxiPCACompBlock with cfg1 config" should "pass" in {
    val cfg = PCAConfigPresets.cfg1.copy(seed = Some(1))
    val td = new PCATestData(cfg)
    td.printInfo()
    testAxiPCACompBlock(cfg, td, blockid = 0)
  }

  "AxiPCACompBlock with medium config" should "pass" in {
    val cfg = PCAConfigPresets.medium.copy(seed = Some(2))
    val td = new PCATestData(cfg)
    td.printInfo()
    testAxiPCACompBlock(cfg, td, blockid = 0)
  }

  "AxiPCACompBlock with large config" should "pass" in {
    val cfg = PCAConfigPresets.large.copy(seed = Some(3))
    val td = new PCATestData(cfg)
    td.printInfo()
    testAxiPCACompBlock(cfg, td, blockid = 0)
  }
}
