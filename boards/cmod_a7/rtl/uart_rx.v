// SPDX-License-Identifier: MIT
// 8N1 UART receiver. CLKS_PER_BIT = clock frequency / baud rate (>= 4).
`default_nettype none
module uart_rx #(
    parameter CLKS_PER_BIT = 12
) (
    input  wire       clk,
    input  wire       rst,
    input  wire       rxd,
    output reg        valid,
    output reg  [7:0] data
);
    localparam CNT_W = $clog2(CLKS_PER_BIT + 1);

    reg [1:0]       sync;
    reg             busy;
    reg [CNT_W-1:0] cnt;
    reg [3:0]       bit_idx;
    reg [7:0]       shift;
    wire            rx = sync[1];

    always @(posedge clk) begin
        sync  <= {sync[0], rxd};
        valid <= 1'b0;
        if (rst) begin
            sync <= 2'b11;
            busy <= 1'b0;
        end else if (!busy) begin
            if (!rx) begin                      // start bit: sample mid-bit from here
                busy    <= 1'b1;
                cnt     <= (CLKS_PER_BIT / 2) - 1;
                bit_idx <= 4'd0;
            end
        end else if (cnt != 0) begin
            cnt <= cnt - 1'b1;
        end else begin
            cnt     <= CLKS_PER_BIT - 1;
            bit_idx <= bit_idx + 1'b1;
            if (bit_idx == 4'd0) begin
                if (rx) busy <= 1'b0;           // glitch, not a start bit
            end else if (bit_idx == 4'd9) begin
                busy <= 1'b0;
                if (rx) begin                   // stop bit present
                    valid <= 1'b1;
                    data  <= shift;
                end
            end else begin
                shift <= {rx, shift[7:1]};
            end
        end
    end
endmodule
`default_nettype wire
