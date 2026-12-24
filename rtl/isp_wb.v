// SPDX-License-Identifier: MIT
// White balance: per-colour digital gain on the Bayer mosaic (U4.8, 256 = 1.0).
// The gains are sampled on the first pixel of every frame so that they never
// change inside a frame.
`default_nettype none
module isp_wb #(
    parameter BITS = 10,
    parameter CW   = 12
) (
    input  wire            clk,
    input  wire            rst,
    input  wire [CW-1:0]   cfg_width,
    input  wire [1:0]      cfg_bayer,
    input  wire [11:0]     gain_r,
    input  wire [11:0]     gain_g,
    input  wire [11:0]     gain_b,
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

    reg [11:0] gr_q, gg_q, gb_q;
    wire load = in_valid & in_sof;
    wire [11:0] gr = load ? gain_r : gr_q;
    wire [11:0] gg = load ? gain_g : gg_q;
    wire [11:0] gb = load ? gain_b : gb_q;

    wire px = x[0] ^ cfg_bayer[0];
    wire py = y[0] ^ cfg_bayer[1];
    wire [11:0] gain = (px == py) ? (px ? gb : gr) : gg;

    reg              s1_valid, s1_sof;
    reg [BITS+11:0]  s1_prod;
    wire [BITS+11:0] rounded = s1_prod + 8'd128;
    wire [BITS+3:0]  scaled  = rounded[BITS+11:8];

    always @(posedge clk) begin
        if (rst) begin
            s1_valid  <= 1'b0;
            s1_sof    <= 1'b0;
            out_valid <= 1'b0;
            out_sof   <= 1'b0;
            gr_q      <= 12'd256;
            gg_q      <= 12'd256;
            gb_q      <= 12'd256;
        end else begin
            s1_valid  <= in_valid;
            s1_sof    <= in_valid & in_sof;
            out_valid <= s1_valid;
            out_sof   <= s1_sof;
            if (load) begin
                gr_q <= gain_r;
                gg_q <= gain_g;
                gb_q <= gain_b;
            end
        end
        s1_prod  <= in_data * gain;
        out_data <= (|scaled[BITS+3:BITS]) ? {BITS{1'b1}} : scaled[BITS-1:0];
    end
endmodule
`default_nettype wire
