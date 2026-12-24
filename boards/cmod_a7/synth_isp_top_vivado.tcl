# Vivado netlist of the ISP alone (isp_top, synthesised out of context) for
# gate-level simulation, the counterpart of build/cmod_a7/isp_top_synth.v in
# the open-source flow:
#
#   vivado -mode batch -source boards/cmod_a7/synth_isp_top_vivado.tcl
#   python tb/run_tests.py --sim xsim --gate build/vivado_isp_top/isp_top_funcsim.v
#
# Optional argument: the part (-tclargs xc7a15tcpg236-1).

set here [file normalize [file dirname [info script]]]
set root [file normalize [file join $here .. ..]]
set part [expr {[llength $argv] > 0 ? [lindex $argv 0] : "xc7a35tcpg236-1"}]
set out  [file join $root build vivado_isp_top]
file mkdir $out

read_verilog [glob [file join $root rtl *.v]]
synth_design -top isp_top -part $part -mode out_of_context -include_dirs [file join $root rtl]
report_utilization -file [file join $out utilization_synth.rpt]
write_verilog -mode funcsim -force [file join $out isp_top_funcsim.v]
puts "DONE: [file join $out isp_top_funcsim.v]"
