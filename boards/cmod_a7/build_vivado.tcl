# Bitstream with Vivado, non-project mode. Run from anywhere:
#
#   vivado -mode batch -source boards/cmod_a7/build_vivado.tcl
#   vivado -mode batch -source boards/cmod_a7/build_vivado.tcl -tclargs <part> <clock_ns> <tag> <baud>
#
#   part      default xc7a35tcpg236-1 (Cmod A7-35T); xc7a15tcpg236-1 for the A7-15T
#   clock_ns  period of the oscillator; default 83.33 (the real 12 MHz), from
#             which an MMCM makes the 48 MHz the design runs at. Any other value,
#             e.g. 8.0, is for finding out how fast the design can go: it leaves
#             the MMCM out and applies to the design clock directly.
#   tag       output directory name under build/, default "vivado"
#   baud      UART rate, default 12000000; at most 48 MHz / 4
#
# Outputs in build/<tag>/: cmod_a7_isp.bit, utilization.rpt, timing.rpt,
# top_funcsim.v (post-synthesis netlist for tb/ with -DGATE), runtime.txt.
#
# Run with Vivado 2026.1 on Windows. Start it from a directory with a short path
# there: Vivado puts deeply nested temporary files in the current directory and
# crashes when their paths get too long.

set here  [file normalize [file dirname [info script]]]
set root  [file normalize [file join $here .. ..]]
set part  [expr {[llength $argv] > 0 ? [lindex $argv 0] : "xc7a35tcpg236-1"}]
set clk   [expr {[llength $argv] > 1 ? [lindex $argv 1] : "83.33"}]
set tag   [expr {[llength $argv] > 2 ? [lindex $argv 2] : "vivado"}]
set generics [expr {[llength $argv] > 3 ? "BAUD=[lindex $argv 3]" : ""}]
if {$clk != 83.33} { set generics {CLK_HZ=12000000 BAUD=3000000} }
set out   [file join $root build $tag]
file mkdir $out
set t0 [clock seconds]

# constraints, with the clock period replaced if one was given
set f [open [file join $here cmod_a7.xdc] r]
set xdc [read $f]
close $f
set half [format %.3f [expr {$clk / 2.0}]]
if {![regsub -- {-period 83\.33 -waveform \{0 41\.66\}} $xdc \
        "-period $clk -waveform {0 $half}" xdc]} {
    error "create_clock line not found in cmod_a7.xdc"
}
set f [open [file join $out constraints.xdc] w]
puts -nonewline $f $xdc
close $f

read_verilog [concat [glob [file join $root rtl *.v]] [glob [file join $here rtl *.v]]]
read_xdc [file join $out constraints.xdc]

synth_design -top cmod_a7_uart_top -part $part -include_dirs [file join $root rtl] \
    {*}[expr {$generics ne "" ? [list -generic $generics] : {}}]
set t_synth [clock seconds]
report_utilization -file [file join $out utilization_synth.rpt]
write_verilog -mode funcsim -force [file join $out top_funcsim.v]
# from here on the period of the clock the logic runs on, behind the MMCM
set clk [get_property PERIOD [get_clocks \
    [get_property ENDPOINT_CLOCK [get_timing_paths -max_paths 1 -setup]]]]

opt_design
place_design
phys_opt_design
route_design
set t_route [clock seconds]

report_utilization    -file [file join $out utilization.rpt]
report_utilization    -hierarchical -file [file join $out utilization_hier.rpt]
report_timing_summary -file [file join $out timing.rpt]
report_drc            -file [file join $out drc.rpt]
write_checkpoint -force [file join $out routed.dcp]
write_bitstream  -force [file join $out cmod_a7_isp.bit]
set t_bit [clock seconds]

set wns [get_property SLACK [get_timing_paths -max_paths 1 -setup]]
set f [open [file join $out runtime.txt] w]
puts $f "part $part"
puts $f "clock_period_ns $clk"
puts $f "setup_wns_ns $wns"
puts $f "fmax_mhz [format %.2f [expr {1000.0 / ($clk - $wns)}]]"
puts $f "synth_seconds [expr {$t_synth - $t0}]"
puts $f "place_route_seconds [expr {$t_route - $t_synth}]"
puts $f "bitstream_seconds [expr {$t_bit - $t_route}]"
close $f
puts "DONE: [file join $out cmod_a7_isp.bit]"
