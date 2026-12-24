// SPDX-License-Identifier: MIT
// Gamma / tone curve: one 2^BITS x 8 lookup table per channel, initialised with
// the sRGB transfer curve and reloadable at run time through lut_we/addr/data
// (all three tables are written together). Output is {R, G, B}, 8 bits each.
`default_nettype none
module isp_gamma_lut #(
    parameter BITS = 10
) (
    input  wire            clk,
    input  wire            we,
    input  wire [BITS-1:0] waddr,
    input  wire [7:0]      wdata,
    input  wire [BITS-1:0] raddr,
    output reg  [7:0]      rdata
);
    reg [7:0] mem [0:(1<<BITS)-1];
    initial begin
`include "gamma_srgb.vh"
    end
    always @(posedge clk) begin
        if (we) mem[waddr] <= wdata;
        rdata <= mem[raddr];
    end
endmodule

module isp_gamma #(
    parameter BITS = 10
) (
    input  wire              clk,
    input  wire              rst,
    input  wire              cfg_en,
    input  wire              lut_we,
    input  wire [BITS-1:0]   lut_addr,
    input  wire [7:0]        lut_data,
    input  wire              in_valid,
    input  wire              in_sof,
    input  wire [3*BITS-1:0] in_data,
    output reg               out_valid,
    output reg               out_sof,
    output reg  [23:0]       out_data
);
    reg          s1_valid, s1_sof;
    reg  [23:0]  s1_bypass;
    wire [23:0]  lut_q;

    genvar c;
    generate
        for (c = 0; c < 3; c = c + 1) begin : g_lut
            isp_gamma_lut #(.BITS(BITS)) u_lut (
                .clk(clk), .we(lut_we), .waddr(lut_addr), .wdata(lut_data),
                .raddr(in_data[c*BITS +: BITS]), .rdata(lut_q[c*8 +: 8])
            );
        end
    endgenerate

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
        s1_bypass <= {in_data[3*BITS-1 -: 8], in_data[2*BITS-1 -: 8], in_data[BITS-1 -: 8]};
        out_data  <= cfg_en ? lut_q : s1_bypass;
    end
endmodule
`default_nettype wire
