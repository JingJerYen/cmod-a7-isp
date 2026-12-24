# Load a bitstream into the Cmod A7 over its USB-JTAG (volatile).
#
#   vivado -mode batch -source boards/cmod_a7/program_vivado.tcl
#   vivado -mode batch -source boards/cmod_a7/program_vivado.tcl -tclargs path/to/file.bit
#
# NOTE: written without access to Vivado or a board; it has not been run yet.
set here [file normalize [file dirname [info script]]]
set bit  [expr {[llength $argv] > 0 ? [lindex $argv 0] :
                [file join $here .. .. build vivado cmod_a7_isp.bit]}]

open_hw_manager
connect_hw_server
open_hw_target
set dev [lindex [get_hw_devices xc7a*] 0]
current_hw_device $dev
set_property PROGRAM.FILE [file normalize $bit] $dev
program_hw_devices $dev
close_hw_manager
puts "programmed [get_property PART $dev] with $bit"
