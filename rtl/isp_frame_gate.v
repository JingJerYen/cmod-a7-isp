// SPDX-License-Identifier: MIT
// Lets exactly cfg_width x cfg_height pixels through after each sof and drops
// everything else, so that padding fed in to flush a last frame never shows up
// at the output.
`default_nettype none
module isp_frame_gate #(
    parameter DW = 24,
    parameter CW = 12
) (
    input  wire          clk,
    input  wire          rst,
    input  wire [CW-1:0] cfg_width,
    input  wire [CW-1:0] cfg_height,
    input  wire          in_valid,
    input  wire          in_sof,
    input  wire [DW-1:0] in_data,
    output reg           out_valid,
    output reg           out_sof,
    output reg  [DW-1:0] out_data
);
    reg [CW-1:0] x, y;
    reg          open;

    wire start    = in_valid & in_sof;
    wire [CW-1:0] cur_x = start ? {CW{1'b0}} : x;
    wire [CW-1:0] cur_y = start ? {CW{1'b0}} : y;
    wire pass     = in_valid & (start | open);
    wire last_col = (cur_x == cfg_width - 1'b1);
    wire last_row = (cur_y == cfg_height - 1'b1);

    always @(posedge clk) begin
        if (rst) begin
            open      <= 1'b0;
            x         <= {CW{1'b0}};
            y         <= {CW{1'b0}};
            out_valid <= 1'b0;
            out_sof   <= 1'b0;
        end else begin
            out_valid <= pass;
            out_sof   <= start;
            if (pass) begin
                open <= ~(last_col & last_row);
                x    <= last_col ? {CW{1'b0}} : cur_x + 1'b1;
                y    <= last_col ? cur_y + 1'b1 : cur_y;
            end
        end
        out_data <= in_data;
    end
endmodule
`default_nettype wire
