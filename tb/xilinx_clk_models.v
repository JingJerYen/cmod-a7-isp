// SPDX-License-Identifier: MIT
// Behavioural models of the clocking primitives in boards/cmod_a7/rtl/clk_gen.v
// for simulators without Xilinx' unisim library. Only integer ratios from
// CLKIN1 to CLKOUT0 are supported, with CLKFBOUT wired to CLKFBIN.
`timescale 1ps/1ps
module MMCME2_BASE #(
    parameter      BANDWIDTH = "OPTIMIZED",
    parameter real CLKIN1_PERIOD = 0.0, CLKFBOUT_MULT_F = 5.0, CLKOUT0_DIVIDE_F = 1.0,
    parameter real CLKFBOUT_PHASE = 0.0, REF_JITTER1 = 0.0,
    parameter real CLKOUT0_DUTY_CYCLE = 0.5, CLKOUT1_DUTY_CYCLE = 0.5, CLKOUT2_DUTY_CYCLE = 0.5,
    parameter real CLKOUT3_DUTY_CYCLE = 0.5, CLKOUT4_DUTY_CYCLE = 0.5, CLKOUT5_DUTY_CYCLE = 0.5,
    parameter real CLKOUT6_DUTY_CYCLE = 0.5,
    parameter real CLKOUT0_PHASE = 0.0, CLKOUT1_PHASE = 0.0, CLKOUT2_PHASE = 0.0,
    parameter real CLKOUT3_PHASE = 0.0, CLKOUT4_PHASE = 0.0, CLKOUT5_PHASE = 0.0,
    parameter real CLKOUT6_PHASE = 0.0,
    parameter integer DIVCLK_DIVIDE = 1, CLKOUT1_DIVIDE = 1, CLKOUT2_DIVIDE = 1,
    parameter integer CLKOUT3_DIVIDE = 1, CLKOUT4_DIVIDE = 1, CLKOUT5_DIVIDE = 1,
    parameter integer CLKOUT6_DIVIDE = 1,
    parameter      CLKOUT4_CASCADE = "FALSE", STARTUP_WAIT = "FALSE"
) (
    input  wire CLKIN1, CLKFBIN, RST, PWRDWN,
    output wire CLKFBOUT, CLKFBOUTB, CLKOUT0B, CLKOUT1, CLKOUT1B, CLKOUT2, CLKOUT2B,
    output wire CLKOUT3, CLKOUT3B, CLKOUT4, CLKOUT5, CLKOUT6,
    output reg  CLKOUT0, LOCKED
);
    integer ratio, edges, k;
    realtime last, period;

    initial begin
        CLKOUT0 = 1'b0;
        LOCKED  = 1'b0;
        edges   = 0;
        last    = 0;
        ratio   = $rtoi(CLKFBOUT_MULT_F / (DIVCLK_DIVIDE * CLKOUT0_DIVIDE_F) + 0.5);
        if (ratio * DIVCLK_DIVIDE * CLKOUT0_DIVIDE_F != CLKFBOUT_MULT_F) begin
            $display("MMCME2_BASE model: only integer clock ratios are supported");
            $finish;
        end
    end

    // `ratio` output periods per input period, realigned at every input edge
    always @(posedge CLKIN1) begin
        period = $realtime - last;
        last   = $realtime;
        edges  = edges + 1;
        if (edges > 2) begin
            CLKOUT0 = 1'b1;
            for (k = 1; k < 2 * ratio; k = k + 1) #(period / (2 * ratio)) CLKOUT0 = ~CLKOUT0;
        end
        if (edges > 100) LOCKED = 1'b1;
    end

    assign CLKOUT0B = ~CLKOUT0;
    assign CLKFBOUT = CLKIN1;
    assign CLKFBOUTB = ~CLKIN1;
    assign {CLKOUT1, CLKOUT1B, CLKOUT2, CLKOUT2B, CLKOUT3, CLKOUT3B, CLKOUT4, CLKOUT5, CLKOUT6} = 9'd0;
endmodule

`ifndef GATE            // Yosys' cell library has its own BUFG
module BUFG (input wire I, output wire O);
    assign O = I;
endmodule
`endif
