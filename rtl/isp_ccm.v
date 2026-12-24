// SPDX-License-Identifier: MIT
// 3x3 colour correction matrix. Coefficients are signed S3.8 (256 = 1.0),
// packed row-major: cfg_ccm[(3*row+col)*12 +: 12], row = output channel
// (0 = R), col = input channel.
`default_nettype none
module isp_ccm #(
    parameter BITS = 10
) (
    input  wire              clk,
    input  wire              rst,
    input  wire              cfg_en,
    input  wire [9*12-1:0]   cfg_ccm,
    input  wire              in_valid,
    input  wire              in_sof,
    input  wire [3*BITS-1:0] in_data,
    output reg               out_valid,
    output reg               out_sof,
    output reg  [3*BITS-1:0] out_data
);
    localparam PW = BITS + 13;                 // product width
    localparam AW = PW + 2;                    // accumulator width

    reg                 s1_valid, s1_sof;
    reg [3*BITS-1:0]    s1_bypass;
    reg signed [PW-1:0] s1_p [0:8];

    wire signed [BITS:0] in_c [0:2];
    assign in_c[0] = {1'b0, in_data[2*BITS +: BITS]};   // R
    assign in_c[1] = {1'b0, in_data[1*BITS +: BITS]};   // G
    assign in_c[2] = {1'b0, in_data[0*BITS +: BITS]};   // B

    function [BITS-1:0] clamp;
        input signed [AW-1:0] acc;
        reg signed [AW-1:0] s;
        begin
            s = (acc + 128) >>> 8;
            if (s < 0)                       clamp = {BITS{1'b0}};
            else if (|s[AW-2:BITS])          clamp = {BITS{1'b1}};
            else                             clamp = s[BITS-1:0];
        end
    endfunction

    wire signed [AW-1:0] acc_r = s1_p[0] + s1_p[1] + s1_p[2];
    wire signed [AW-1:0] acc_g = s1_p[3] + s1_p[4] + s1_p[5];
    wire signed [AW-1:0] acc_b = s1_p[6] + s1_p[7] + s1_p[8];

    integer i;
    always @(posedge clk) begin
        if (rst) begin
            s1_valid  <= 1'b0;
            s1_sof    <= 1'b0;
            out_valid <= 1'b0;
            out_sof   <= 1'b0;
        end else begin
            s1_valid  <= in_valid;
            s1_sof    <= in_valid & in_sof;
            out_valid <= s1_valid;
            out_sof   <= s1_sof;
        end
        s1_bypass <= in_data;
        for (i = 0; i < 9; i = i + 1)
            s1_p[i] <= $signed(cfg_ccm[i*12 +: 12]) * in_c[i % 3];
        out_data <= cfg_en ? {clamp(acc_r), clamp(acc_g), clamp(acc_b)} : s1_bypass;
    end
endmodule
`default_nettype wire
