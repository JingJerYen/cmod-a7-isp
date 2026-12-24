# Bitstream with Vivado (non-project mode). Works for both board variants:
#
#   cd boards/cmod_a7
#   vivado -mode batch -source build_vivado.tcl                       ;# A7-35T
#   vivado -mode batch -source build_vivado.tcl -tclargs xc7a15tcpg236-1
#
# NOTE: this script was written without access to Vivado and has not been run.
set part [expr {$argc > 0 ? [lindex $argv 0] : "xc7a35tcpg236-1"}]
set out  ../../build/vivado
file mkdir $out

read_verilog [glob ../../rtl/*.v] [glob rtl/*.v]
read_xdc cmod_a7.xdc
synth_design -top cmod_a7_uart_top -part $part -include_dirs ../../rtl
opt_design
place_design
route_design
report_utilization    -file $out/utilization.rpt
report_timing_summary -file $out/timing.rpt
write_bitstream -force $out/cmod_a7_isp.bit
