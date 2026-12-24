// SPDX-License-Identifier: MIT
// Optional RGB -> YCbCr conversion (BT.601 full range, as used by JFIF).
// cfg_en = 0 passes {R, G, B} through with the same latency;
// cfg_en = 1 outputs {Y, Cb, Cr}.
`default_nettype none
module isp_csc (
    input  wire        clk,
    input  wire        rst,
    input  wire        cfg_en,
    input  wire        in_valid,
    input  wire        in_sof,
    input  wire [23:0] in_data,
    output reg         out_valid,
    output reg         out_sof,
    output reg  [23:0] out_data
);
    wire signed [17:0] r = {10'd0, in_data[23:16]};
    wire signed [17:0] g = {10'd0, in_data[15:8]};
    wire signed [17:0] b = {10'd0, in_data[7:0]};

    reg               s1_valid, s1_sof;
    reg [23:0]        s1_bypass;
    reg signed [17:0] s1_y, s1_cb, s1_cr;

    function [7:0] clamp8;
        input signed [17:0] v;
        begin
            if (v < 0)            clamp8 = 8'd0;
            else if (v > 18'sd255) clamp8 = 8'd255;
            else                  clamp8 = v[7:0];
        end
    endfunction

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
        s1_y      <=  18'sd77  * r + 18'sd150 * g + 18'sd29  * b + 18'sd128;
        s1_cb     <= -18'sd43  * r - 18'sd85  * g + 18'sd128 * b + 18'sd128;
        s1_cr     <=  18'sd128 * r - 18'sd107 * g - 18'sd21  * b + 18'sd128;
        out_data  <= cfg_en ? {clamp8(s1_y >>> 8),
                               clamp8((s1_cb >>> 8) + 18'sd128),
                               clamp8((s1_cr >>> 8) + 18'sd128)}
                            : s1_bypass;
    end
endmodule
`default_nettype wire
