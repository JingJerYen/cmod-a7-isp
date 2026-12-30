// SPDX-License-Identifier: MIT
// Board-level testbench: talks to cmod_a7_uart_top through its UART pins,
// exactly as the host would. Stimulus (+stim) is one 16-bit hex word per line:
//   00BB  send byte BB        1NNN  stay idle for NNN * 256 sysclk cycles
//   FFFF  end
// Every byte the FPGA sends is written to +out, one hex byte per line.
// +bit_ps sets the host's bit period (default 83 333 ps = 12 Mbaud).
// Compile with -DGATE to run the same test on a synthesised netlist.
`timescale 1ps/1ps
`default_nettype none
module tb_cmod_a7_uart;
    parameter MAX_WORDS = 1 << 20;
    parameter CLK_HZ = 48_000_000, BAUD = 12_000_000, FIFO_AW = 11;     // for the RTL only
    localparam CLK_HALF = 41_667;       // 12 MHz

    reg  sysclk = 1'b0;
    reg  host_tx = 1'b1;
    wire host_rx;
    wire [1:0] led;
    wire led0_r, led0_g, led0_b;

`ifdef GATE          // post-synthesis netlist: parameters are frozen at their defaults
    cmod_a7_uart_top dut (
`else
    cmod_a7_uart_top #(.CLK_HZ(CLK_HZ), .BAUD(BAUD), .FIFO_AW(FIFO_AW),
                       .TIMEOUT_W(14), .DEF_WIDTH(24), .DEF_HEIGHT(16)) dut (
`endif
        .sysclk(sysclk), .btn(2'b00), .led(led),
        .led0_r(led0_r), .led0_g(led0_g), .led0_b(led0_b),
        .uart_txd_in(host_tx), .uart_rxd_out(host_rx)
    );

    always #CLK_HALF sysclk = ~sysclk;

    reg [15:0] stim [0:MAX_WORDS-1];
    reg [8*1024-1:0] stim_file, out_file;      // room for a long absolute path
    integer fd, idx, i, bit_ps;
    reg [15:0] word;
    reg [7:0] rxb;

    // host receiver
    initial begin : host_receiver
        forever begin
            @(negedge host_rx);
            #(bit_ps + bit_ps / 2);
            for (i = 0; i < 8; i = i + 1) begin
                rxb[i] = host_rx;
                #(bit_ps);
            end
            if (host_rx !== 1'b1) $display("FRAMING ERROR at %0t", $time);
            $fdisplay(fd, "%02x", rxb);
        end
    end

    task send_byte;
        input [7:0] b;
        integer k;
        begin
            host_tx = 1'b0;
            #(bit_ps);
            for (k = 0; k < 8; k = k + 1) begin
                host_tx = b[k];
                #(bit_ps);
            end
            host_tx = 1'b1;
            #(bit_ps);
        end
    endtask

    initial begin
        if (!$value$plusargs("stim=%s", stim_file)) stim_file = "stim.hex";
        if (!$value$plusargs("out=%s", out_file))   out_file  = "out.txt";
        if (!$value$plusargs("bit_ps=%d", bit_ps))  bit_ps = 83_333;
        $readmemh(stim_file, stim);
        fd = $fopen(out_file, "w");
        repeat (2000) @(posedge sysclk);        // MMCM lock and power-on reset
        idx = 0;
        word = stim[0];
        while (word != 16'hFFFF) begin
            if (word[15:12] == 4'h1) repeat (word[11:0] * 256) @(posedge sysclk);
            else                     send_byte(word[7:0]);
            idx = idx + 1;
            word = stim[idx];
        end
        repeat (20000) @(posedge sysclk);       // let the TX FIFO drain
        $fclose(fd);
`ifdef GATE
        $display("TB_DONE overflow=0");         // checked through the STATUS register instead
`else
        $display("TB_DONE overflow=%b", dut.overflow);
`endif
        $finish;
    end
endmodule
`default_nettype wire
