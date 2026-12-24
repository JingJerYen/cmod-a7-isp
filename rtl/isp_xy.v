// SPDX-License-Identifier: MIT
// Pixel position tracker for a {valid, sof} stream.
// x/y are the coordinates of the pixel currently on the bus (valid when `valid`).
`default_nettype none
module isp_xy #(
    parameter CW = 12
) (
    input  wire          clk,
    input  wire          rst,
    input  wire [CW-1:0] cfg_width,
    input  wire          valid,
    input  wire          sof,
    output wire [CW-1:0] x,
    output wire [CW-1:0] y,
    output wire          last_col
);
    reg [CW-1:0] xr, yr;   // position of the next pixel if it carries no sof

    wire start = valid & sof;
    assign x = start ? {CW{1'b0}} : xr;
    assign y = start ? {CW{1'b0}} : yr;
    assign last_col = (x == cfg_width - 1'b1);

    always @(posedge clk) begin
        if (rst) begin
            xr <= {CW{1'b0}};
            yr <= {CW{1'b0}};
        end else if (valid) begin
            if (last_col) begin
                xr <= {CW{1'b0}};
                yr <= y + 1'b1;
            end else begin
                xr <= x + 1'b1;
                yr <= y;
            end
        end
    end
endmodule
`default_nettype wire
