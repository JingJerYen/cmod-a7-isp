// SPDX-License-Identifier: MIT
// Black level correction: subtract a per-CFA-channel offset, clamp at zero.
`default_nettype none
module isp_blc #(
    parameter BITS = 10,
    parameter CW   = 12
) (
    input  wire            clk,
    input  wire            rst,
    input  wire [CW-1:0]   cfg_width,
    input  wire [1:0]      cfg_bayer,
    input  wire [BITS-1:0] cfg_blc_r,
    input  wire [BITS-1:0] cfg_blc_gr,
    input  wire [BITS-1:0] cfg_blc_gb,
    input  wire [BITS-1:0] cfg_blc_b,
    input  wire            in_valid,
    input  wire            in_sof,
    input  wire [BITS-1:0] in_data,
    output reg             out_valid,
    output reg             out_sof,
    output reg  [BITS-1:0] out_data
);
    wire [CW-1:0] x, y;
    isp_xy #(.CW(CW)) u_xy (
        .clk(clk), .rst(rst), .cfg_width(cfg_width),
        .valid(in_valid), .sof(in_sof), .x(x), .y(y), .last_col()
    );

    wire px = x[0] ^ cfg_bayer[0];
    wire py = y[0] ^ cfg_bayer[1];
    wire [BITS-1:0] offs = py ? (px ? cfg_blc_b  : cfg_blc_gb)
                              : (px ? cfg_blc_gr : cfg_blc_r);
    wire [BITS:0] diff = {1'b0, in_data} - {1'b0, offs};

    always @(posedge clk) begin
        if (rst) begin
            out_valid <= 1'b0;
            out_sof   <= 1'b0;
        end else begin
            out_valid <= in_valid;
            out_sof   <= in_valid & in_sof;
        end
        out_data <= diff[BITS] ? {BITS{1'b0}} : diff[BITS-1:0];
    end
endmodule
`default_nettype wire
