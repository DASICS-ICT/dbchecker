if {![file exists dbchecker_test/dbchecker_test.xpr]} {
  source dbchecker_test.tcl
  close_project
}
file copy -force dbchecker_sim_tb.sv \
  dbchecker_test/dbchecker_test.srcs/sim_1/imports/sim_env/dbchecker_sim_tb.sv
file copy -force dbchecker_pipeline_tests.svh \
  dbchecker_test/dbchecker_test.srcs/sim_1/imports/sim_env/dbchecker_pipeline_tests.svh
open_project dbchecker_test/dbchecker_test.xpr
set_property file_type SystemVerilog [get_files */DBChecker.v]
if {![info exists ::env(DBCHECKER_SOC_REUSE_BD)] || $::env(DBCHECKER_SOC_REUSE_BD) ne "1"} {
open_bd_design dbchecker_test/dbchecker_test.srcs/sources_1/bd/test_design/test_design.bd
if {[info exists ::env(DBCHECKER_SOC_STRESS)] && $::env(DBCHECKER_SOC_STRESS) eq "1"} {
  # Keep the existing topology; allow enough accepted traffic to exercise Ring
  # ownership and pipeline backpressure beyond the stock two-request limit.
  set_property CONFIG.STRATEGY 2 [get_bd_cells axi_interconnect_1]

}
assign_bd_address -offset 0x40000000 -range 0x00200000 \
  -target_address_space [get_bd_addr_spaces dbchecker_wrapper_0/m_axi_dbte] \
  [get_bd_addr_segs axi_vip_output/S_AXI/Reg] -force
validate_bd_design -force
foreach ic {axi_interconnect_0 axi_interconnect_1} {
  puts "SOC CROSSBAR: $ic read_accept=[get_property CONFIG.S01_READ_ACCEPTANCE [get_bd_cells $ic/xbar]] read_issue=[get_property CONFIG.M00_READ_ISSUING [get_bd_cells $ic/xbar]]"
}
save_bd_design
# Address-map changes alter the generated AXI MMU parameters.  Vivado 2020.2
# otherwise keeps the old 1 MiB MMU output product even though the handoff Tcl
# reports the new 2 MiB segment.
reset_target all [get_files test_design.bd]
generate_target all [get_files test_design.bd]
export_ip_user_files -of_objects [get_files test_design.bd] -no_script -sync -force
}
update_compile_order -fileset sources_1
update_compile_order -fileset sim_1
set xsim_cache "dbchecker_test/dbchecker_test.sim/sim_1/behav/xsim"
if {[file exists $xsim_cache]} {
  file delete -force $xsim_cache
}
launch_simulation
run all
close_sim
close_project
