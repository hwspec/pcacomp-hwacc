package millbuild

import mill.javalib.*

object Deps {
  val chisel = mvn"org.chipsalliance::chisel:7.16.0"
  val chiselPlugin = mvn"org.chipsalliance:::chisel-plugin:7.16.0"
  val garageworks = mvn"io.github.hwspec::garageworks:0.4.0-SNAPSHOT"
  val playJson = mvn"com.typesafe.play::play-json:2.10.0"
  val scalatest = mvn"org.scalatest::scalatest:3.2.16"
}
