# Run in the generated RTL directory. No board access or bitstream programming.
set part xczu19eg-ffvc1760-2-e
set_param general.maxThreads 8
read_verilog -sv DBChecker.v
read_verilog [file normalize [file join [file dirname [info script]] ../../playground/src/dbchecker_wrapper.v]]
synth_design -mode out_of_context -part $part -top dbchecker_wrapper
create_clock -name pl_clk1 -period 4.000 [get_ports clock]
report_utilization -file utilization.rpt
report_timing_summary -file synth_timing.rpt
report_timing -max_paths 30 -nworst 1 -file synth_paths.rpt
opt_design
place_design
phys_opt_design -directive AggressiveExplore
route_design -directive Explore
if {[get_property SLACK [get_timing_paths -delay_type max -max_paths 1]] < 0} {
    phys_opt_design
}
report_route_status -file route.rpt
report_timing_summary -file timing.rpt
report_timing -max_paths 30 -nworst 1 -file paths.rpt
report_utilization -file routed_utilization.rpt
