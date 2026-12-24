// SPDX-License-Identifier: MIT
// Small synchronous FIFO built on a block RAM. Read data appears one cycle
// after `rd_en`; `empty` already accounts for that.
`default_nettype none
module sync_fifo #(
    parameter DW = 8,
    parameter AW = 11
) (
    input  wire          clk,
    input  wire          rst,
    input  wire          wr_en,
    input  wire [DW-1:0] wr_data,
    output wire          full,
    input  wire          rd_en,
    output reg  [DW-1:0] rd_data,
    output wire          empty
);
    reg [DW-1:0] mem [0:(1<<AW)-1];
    reg [AW:0]   wp, rp;

    assign empty = (wp == rp);
    assign full  = (wp[AW] != rp[AW]) && (wp[AW-1:0] == rp[AW-1:0]);

    always @(posedge clk) begin
        if (wr_en && !full) mem[wp[AW-1:0]] <= wr_data;
        if (rd_en && !empty) rd_data <= mem[rp[AW-1:0]];
        if (rst) begin
            wp <= {(AW+1){1'b0}};
            rp <= {(AW+1){1'b0}};
        end else begin
            if (wr_en && !full)  wp <= wp + 1'b1;
            if (rd_en && !empty) rp <= rp + 1'b1;
        end
    end
endmodule
`default_nettype wire
