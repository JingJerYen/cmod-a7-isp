// SPDX-License-Identifier: MIT
// Design clock from the Cmod A7's 12 MHz oscillator:
//   CLK_HZ = 48 MHz  through an MMCM (VCO 12 * 64 = 768 MHz, divided by 16)
//   CLK_HZ = 12 MHz  the oscillator itself, no MMCM
// `locked` is low until the clock can be used. A PLL would not do: its input
// has to be at least 19 MHz, an MMCM's only 10 MHz.
`default_nettype none
module clk_gen #(
    parameter CLK_HZ = 48_000_000
) (
    input  wire sysclk,
    output wire clk,
    output wire locked
);
    generate
        if (CLK_HZ == 12_000_000) begin : g_direct
            assign clk    = sysclk;
            assign locked = 1'b1;
        end else if (CLK_HZ == 48_000_000) begin : g_mmcm
            wire fb, clk_raw;
            MMCME2_BASE #(
                .CLKIN1_PERIOD(83.333), .DIVCLK_DIVIDE(1),
                .CLKFBOUT_MULT_F(64.0), .CLKOUT0_DIVIDE_F(16.0)
            ) u_mmcm (
                .CLKIN1(sysclk), .CLKFBIN(fb), .CLKFBOUT(fb), .CLKFBOUTB(),
                .RST(1'b0), .PWRDWN(1'b0), .LOCKED(locked),
                .CLKOUT0(clk_raw), .CLKOUT0B(), .CLKOUT1(), .CLKOUT1B(), .CLKOUT2(), .CLKOUT2B(),
                .CLKOUT3(), .CLKOUT3B(), .CLKOUT4(), .CLKOUT5(), .CLKOUT6()
            );
            BUFG u_bufg (.I(clk_raw), .O(clk));
        end else begin : g_unsupported
            CLK_HZ_must_be_12_or_48_MHz u_error ();     // stops elaboration
        end
    endgenerate
endmodule
`default_nettype wire
