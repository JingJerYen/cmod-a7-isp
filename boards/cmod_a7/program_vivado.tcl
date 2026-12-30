# Load a bitstream into the Cmod A7 over its USB-JTAG (volatile).
#
#   vivado -mode batch -source boards/cmod_a7/program_vivado.tcl
#   vivado -mode batch -source boards/cmod_a7/program_vivado.tcl -tclargs path/to/file.bit
#
# NOTE: not yet run with a board attached. With Vivado 2026.1 and no board it
# gets as far as the "no JTAG cable found" message below; everything after
# that line is still untested.
set here [file normalize [file dirname [info script]]]
set bit  [file normalize [expr {[llength $argv] > 0 ? [lindex $argv 0] :
                [file join $here .. .. build vivado cmod_a7_isp.bit]}]]
if {![file exists $bit]} {
    error "bitstream not found: $bit (run build_vivado.tcl first)"
}

open_hw_manager
connect_hw_server
if {[llength [get_hw_targets -quiet]] == 0} {
    disconnect_hw_server
    error "no JTAG cable found: is the Cmod A7 plugged in, and are the Digilent\
cable drivers installed (an option of the Vivado installer)?"
}
open_hw_target
set dev [lindex [get_hw_devices xc7a*] 0]
if {$dev eq ""} {
    error "no Artix-7 device on the JTAG chain: [get_hw_devices]"
}
current_hw_device $dev
set_property PROGRAM.FILE $bit $dev
program_hw_devices $dev
puts "programmed [get_property PART $dev] with $bit"
close_hw_target
disconnect_hw_server
close_hw_manager
