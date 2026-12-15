import circt.stage._
import chisel3._
import chisel3.stage._

object Elaborate extends App {
  def checker(): RawModule = sys.env.getOrElse("DBCHECKER_VARIANT", "skio") match {
    case "skio" => new DBChecker.DBChecker
    case "offloading" => new offloading.Offloading
    case "offloading-test" => new offloading.Offloading(0x2a, 0x2b)
    case other => throw new IllegalArgumentException(s"Unknown DBChecker variant: $other")
  }
  (new ChiselStage).execute(
    args,
    Seq(ChiselGeneratorAnnotation(() => checker()))
      :+ CIRCTTargetAnnotation(CIRCTTarget.Verilog)
      :+ FirtoolOption("--disable-annotation-unknown")
      :+ FirtoolOption(
        "--lowering-options=noAlwaysComb,disallowPackedArrays,disallowLocalVariables,locationInfoStyle=wrapInAtSquareBracket"
      )
      :+ FirtoolOption("--lower-memories")
  )
}
