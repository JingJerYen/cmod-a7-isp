// SPDX-License-Identifier: MIT
// Cmod A7 demo: the ISP driven over the on-board USB-UART bridge. Nothing but
// the board and a USB cable is needed. host/isp_uart.py speaks this protocol.
//
// Commands (host -> FPGA):
//   'W' addr lo hi      write a 16-bit ISP register
//   'R' addr            read a register, the FPGA answers with lo hi
//   'F' n0 n1 n2        stream n (24-bit, little endian) pixels. Each pixel is
//                       3 bytes: lo, hi, flags (bit 0 = first pixel of frame).
//                       Every pixel the ISP produces comes back as 3 bytes
//                       R, G, B. Three bytes in for three bytes out keeps both
//                       directions at the same rate, so no flow control is
//                       needed; the FIFO only absorbs baud rate tolerance.
// A command that stalls for ~0.35 s is abandoned, so the link always resyncs.
//
// Everything runs from the 12 MHz board oscillator; no PLL.
`default_nettype none
module cmod_a7_uart_top #(
    parameter CLK_HZ     = 12_000_000,
    parameter BAUD       = 1_000_000,
    parameter TIMEOUT_W  = 22,
    parameter DEF_WIDTH  = 640,
    parameter DEF_HEIGHT = 480
) (
    input  wire       sysclk,
    input  wire [1:0] btn,              // btn[0] = reset
    output wire [1:0] led,
    output wire       led0_r,           // RGB LED, active low
    output wire       led0_g,
    output wire       led0_b,
    input  wire       uart_txd_in,      // host -> FPGA
    output wire       uart_rxd_out      // FPGA -> host
);
    localparam CLKS_PER_BIT = CLK_HZ / BAUD;

    wire clk = sysclk;

    // ------------------------------------------------------------------ reset
    reg [1:0] btn_sync = 2'b00;
    reg [7:0] rst_cnt  = 8'd0;
    reg       rst      = 1'b1;
    always @(posedge clk) begin
        btn_sync <= {btn_sync[0], btn[0]};
        if (btn_sync[1]) begin
            rst_cnt <= 8'd0;
            rst     <= 1'b1;
        end else if (rst_cnt != 8'hFF) begin
            rst_cnt <= rst_cnt + 1'b1;
            rst     <= 1'b1;
        end else begin
            rst     <= 1'b0;
        end
    end

    // ------------------------------------------------------------------- UART
    wire       rx_valid;
    wire [7:0] rx_data;
    uart_rx #(.CLKS_PER_BIT(CLKS_PER_BIT)) u_rx (
        .clk(clk), .rst(rst), .rxd(uart_txd_in), .valid(rx_valid), .data(rx_data)
    );

    reg        fifo_wr;
    reg  [7:0] fifo_wdata;
    wire       fifo_full, fifo_empty;
    wire [7:0] fifo_rdata;
    reg        fifo_rd, tx_valid;
    wire       tx_ready;

    sync_fifo #(.DW(8), .AW(11)) u_fifo (
        .clk(clk), .rst(rst),
        .wr_en(fifo_wr), .wr_data(fifo_wdata), .full(fifo_full),
        .rd_en(fifo_rd), .rd_data(fifo_rdata), .empty(fifo_empty)
    );
    uart_tx #(.CLKS_PER_BIT(CLKS_PER_BIT)) u_tx (
        .clk(clk), .rst(rst), .valid(tx_valid), .data(fifo_rdata),
        .ready(tx_ready), .txd(uart_rxd_out)
    );

    // pop one byte at a time: rd -> data valid -> tx
    always @(posedge clk) begin
        if (rst) begin
            fifo_rd  <= 1'b0;
            tx_valid <= 1'b0;
        end else begin
            fifo_rd  <= tx_ready && !fifo_empty && !fifo_rd && !tx_valid;
            tx_valid <= fifo_rd;
        end
    end

    // -------------------------------------------------------------------- ISP
    reg         reg_we;
    reg  [7:0]  reg_addr;
    reg  [15:0] reg_wdata;
    wire [15:0] reg_rdata;
    reg         pix_valid, pix_sof;
    reg  [9:0]  pix_data;
    wire        out_valid;
    wire [23:0] out_data;
    reg         overflow;

    isp_top #(.BITS(10), .DEF_WIDTH(DEF_WIDTH), .DEF_HEIGHT(DEF_HEIGHT)) u_isp (
        .clk(clk), .rst(rst),
        .reg_we(reg_we), .reg_addr(reg_addr), .reg_wdata(reg_wdata), .reg_rdata(reg_rdata),
        .ext_status({15'd0, overflow}),
        .in_valid(pix_valid), .in_sof(pix_sof), .in_data(pix_data),
        .out_valid(out_valid), .out_sof(), .out_data(out_data)
    );

    // ------------------------------------------------------- command decoder
    localparam S_IDLE = 4'd0, S_W_ADDR = 4'd1, S_W_LO = 4'd2, S_W_HI = 4'd3,
               S_R_ADDR = 4'd4, S_R_SEND = 4'd5,
               S_F_N0 = 4'd6, S_F_N1 = 4'd7, S_F_N2 = 4'd8,
               S_P_LO = 4'd9, S_P_HI = 4'd10, S_P_FLAGS = 4'd11;

    reg [3:0]           state;
    reg [7:0]           lo;
    reg [23:0]          remaining;
    reg [TIMEOUT_W-1:0] idle_cnt;
    reg                 reply_req;

    always @(posedge clk) begin
        reg_we    <= 1'b0;
        pix_valid <= 1'b0;
        reply_req <= 1'b0;
        if (rst) begin
            state    <= S_IDLE;
            idle_cnt <= {TIMEOUT_W{1'b0}};
        end else begin
            if (state == S_IDLE || rx_valid) idle_cnt <= {TIMEOUT_W{1'b0}};
            else                             idle_cnt <= idle_cnt + 1'b1;

            if (state == S_R_SEND) begin
                reply_req <= 1'b1;              // reg_addr is stable, rdata valid
                state     <= S_IDLE;
            end else if (rx_valid) begin
                case (state)
                    S_IDLE: case (rx_data)
                                "W": state <= S_W_ADDR;
                                "R": state <= S_R_ADDR;
                                "F": state <= S_F_N0;
                                default: ;
                            endcase
                    S_W_ADDR: begin reg_addr <= rx_data; state <= S_W_LO; end
                    S_W_LO:   begin lo <= rx_data; state <= S_W_HI; end
                    S_W_HI:   begin
                                  reg_wdata <= {rx_data, lo};
                                  reg_we    <= 1'b1;
                                  state     <= S_IDLE;
                              end
                    S_R_ADDR: begin reg_addr <= rx_data; state <= S_R_SEND; end
                    S_F_N0:   begin remaining[7:0]   <= rx_data; state <= S_F_N1; end
                    S_F_N1:   begin remaining[15:8]  <= rx_data; state <= S_F_N2; end
                    S_F_N2:   begin
                                  remaining[23:16] <= rx_data;
                                  state <= ({rx_data, remaining[15:0]} == 24'd0) ? S_IDLE : S_P_LO;
                              end
                    S_P_LO:   begin lo <= rx_data; state <= S_P_HI; end
                    S_P_HI:   begin pix_data <= {rx_data[1:0], lo}; state <= S_P_FLAGS; end
                    S_P_FLAGS: begin
                                  pix_valid <= 1'b1;
                                  pix_sof   <= rx_data[0];
                                  remaining <= remaining - 1'b1;
                                  state     <= (remaining == 24'd1) ? S_IDLE : S_P_LO;
                              end
                    default:  state <= S_IDLE;
                endcase
            end else if (&idle_cnt) begin
                state <= S_IDLE;                // host went quiet mid-command
            end
        end
    end

    // --------------------------------------------- reply / pixel serialiser
    reg [23:0] ser_data;
    reg [1:0]  ser_left;

    always @(posedge clk) begin
        fifo_wr <= 1'b0;
        if (rst) begin
            ser_left <= 2'd0;
            overflow <= 1'b0;
        end else begin
            if (out_valid) begin
                ser_data <= out_data;                       // R, G, B
                ser_left <= 2'd3;
            end else if (reply_req) begin
                ser_data <= {reg_rdata[7:0], reg_rdata[15:8], 8'h00};   // lo, hi
                ser_left <= 2'd2;
            end else if (ser_left != 2'd0) begin
                fifo_wr    <= 1'b1;
                fifo_wdata <= ser_data[23:16];
                ser_data   <= {ser_data[15:0], 8'h00};
                ser_left   <= ser_left - 1'b1;
                if (fifo_full) overflow <= 1'b1;
            end
            // reading STATUS clears the sticky overflow flag
            if (reply_req && reg_addr == 8'h30) overflow <= 1'b0;
        end
    end

    // ------------------------------------------------------------------- LEDs
    reg [23:0] beat = 24'd0;
    always @(posedge clk) beat <= beat + 1'b1;

    wire streaming = (state >= S_P_LO);
    assign led[0] = beat[23];           // heartbeat, ~0.7 Hz
    assign led[1] = streaming;
    assign led0_r = ~overflow;
    assign led0_g = ~(streaming & beat[18]);
    assign led0_b = 1'b1;

    // btn[1] is unused
    wire _unused = &{1'b0, btn[1]};
endmodule
`default_nettype wire
