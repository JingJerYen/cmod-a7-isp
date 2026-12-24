// SPDX-License-Identifier: MIT
// 8N1 UART transmitter. `ready` is high when a byte can be accepted.
`default_nettype none
module uart_tx #(
    parameter CLKS_PER_BIT = 12
) (
    input  wire       clk,
    input  wire       rst,
    input  wire       valid,
    input  wire [7:0] data,
    output wire       ready,
    output reg        txd
);
    localparam CNT_W = $clog2(CLKS_PER_BIT + 1);

    reg [CNT_W-1:0] cnt;
    reg [3:0]       bits_left;
    reg [8:0]       shift;

    assign ready = (bits_left == 4'd0);

    always @(posedge clk) begin
        if (rst) begin
            bits_left <= 4'd0;
            txd       <= 1'b1;
        end else if (ready) begin
            if (valid) begin
                txd       <= 1'b0;              // start bit
                shift     <= {1'b1, data};      // data, then stop bit
                bits_left <= 4'd10;
                cnt       <= CLKS_PER_BIT - 1;
            end
        end else if (cnt != 0) begin
            cnt <= cnt - 1'b1;
        end else begin
            cnt       <= CLKS_PER_BIT - 1;
            bits_left <= bits_left - 1'b1;
            if (bits_left != 4'd1) begin
                txd   <= shift[0];
                shift <= {1'b1, shift[8:1]};
            end
        end
    end
endmodule
`default_nettype wire
