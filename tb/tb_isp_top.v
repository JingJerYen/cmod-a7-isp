// SPDX-License-Identifier: MIT
// File-driven testbench for isp_top. Reads tb stimulus words from +stim=<file>
// and writes every output pixel to +out=<file>. See tb/run_tests.py.
//
//   1AAADDDD  write register AA with DDDD
//   2S00DDDD  pixel DDDD, S = start of frame
//   3000NNNN  idle for NNNN clocks
//   4AAADDDD  read register AA and expect DDDD
//   F0000000  end of stimulus
`timescale 1ns/1ps
`default_nettype none
module tb_isp_top;
    parameter MAX_WORDS = 1 << 22;

    reg         clk = 1'b0;
    reg         rst = 1'b1;
    reg         reg_we = 1'b0;
    reg  [7:0]  reg_addr = 8'd0;
    reg  [15:0] reg_wdata = 16'd0;
    wire [15:0] reg_rdata;
    reg         in_valid = 1'b0;
    reg         in_sof = 1'b0;
    reg  [9:0]  in_data = 10'd0;
    wire        out_valid, out_sof;
    wire [23:0] out_data;

`ifdef GATE
    isp_top dut (
`else
    isp_top #(.BITS(10)) dut (
`endif
        .clk(clk), .rst(rst),
        .reg_we(reg_we), .reg_addr(reg_addr), .reg_wdata(reg_wdata), .reg_rdata(reg_rdata),
        .ext_status(16'h0000),
        .in_valid(in_valid), .in_sof(in_sof), .in_data(in_data),
        .out_valid(out_valid), .out_sof(out_sof), .out_data(out_data)
    );

    always #5 clk = ~clk;

    reg [31:0] stim [0:MAX_WORDS-1];
    reg [8*1024-1:0] stim_file, out_file;      // room for a long absolute path
    integer fd, idx, gap, seed, n, errors;
    reg [31:0] word;

    always @(posedge clk)
        if (out_valid) $fdisplay(fd, "%b %06x", out_sof, out_data);

    initial begin
        if (!$value$plusargs("stim=%s", stim_file)) stim_file = "stim.hex";
        if (!$value$plusargs("out=%s", out_file))   out_file  = "out.txt";
        if (!$value$plusargs("gap=%d", gap))        gap = 0;
        if (!$value$plusargs("seed=%d", seed))      seed = 1;
        $readmemh(stim_file, stim);
        fd = $fopen(out_file, "w");
        errors = 0;
        // 16 clocks = 160 ns: Xilinx' simulation primitives hold every flip-flop
        // in global set/reset (glbl.GSR) for the first 100 ns of a netlist run
        repeat (16) @(posedge clk);
        rst <= 1'b0;
        repeat (4) @(posedge clk);

        idx = 0;
        word = stim[0];
        while (word[31:28] != 4'hF) begin
            case (word[31:28])
                4'h1: begin
                    reg_we <= 1'b1; reg_addr <= word[23:16]; reg_wdata <= word[15:0];
                    @(posedge clk);
                    reg_we <= 1'b0;
                end
                4'h2: begin
                    if (gap > 0) begin
                        n = $urandom(seed) % (gap + 1);
                        repeat (n) @(posedge clk);
                    end
                    in_valid <= 1'b1; in_sof <= word[24]; in_data <= word[9:0];
                    @(posedge clk);
                    in_valid <= 1'b0; in_sof <= 1'b0;
                end
                4'h3: repeat (word[15:0]) @(posedge clk);
                4'h4: begin
                    reg_addr <= word[23:16];
                    @(posedge clk);
                    if (reg_rdata !== word[15:0]) begin
                        $display("REG MISMATCH addr %02x: got %04x, expected %04x",
                                 word[23:16], reg_rdata, word[15:0]);
                        errors = errors + 1;
                    end
                end
                default: begin
                    $display("bad stimulus word %08x at %0d", word, idx);
                    $finish;
                end
            endcase
            idx = idx + 1;
            word = stim[idx];
        end
        repeat (64) @(posedge clk);
        $fclose(fd);
        $display("TB_DONE errors=%0d", errors);
        $finish;
    end
endmodule
`default_nettype wire
