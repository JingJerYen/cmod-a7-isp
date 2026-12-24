// SPDX-License-Identifier: MIT
// Minimal behavioural model of the Xilinx RAMB18E1 primitive for gate-level
// simulation of Yosys netlists (Yosys ships only a black box for it).
// Covers what Yosys infers for this project: RAM_MODE "TDP", port widths of
// 0, 9 or 18 bits, no output registers, no resets. Reads return the old
// contents when the other port writes the same address on the same edge.
`timescale 1ps/1ps
module RAMB18E1 (
    input  wire        CLKARDCLK, CLKBWRCLK,
    input  wire        ENARDEN, ENBWREN,
    input  wire        REGCEAREGCE, REGCEB,
    input  wire        RSTRAMARSTRAM, RSTRAMB, RSTREGARSTREG, RSTREGB,
    input  wire [13:0] ADDRARDADDR, ADDRBWRADDR,
    input  wire [15:0] DIADI, DIBDI,
    input  wire [1:0]  DIPADIP, DIPBDIP,
    input  wire [1:0]  WEA,
    input  wire [3:0]  WEBWE,
    output reg  [15:0] DOADO, DOBDO,
    output reg  [1:0]  DOPADOP, DOPBDOP
);
    parameter integer DOA_REG = 0;
    parameter integer DOB_REG = 0;
    parameter [17:0]  INIT_A = 18'h0, INIT_B = 18'h0, SRVAL_A = 18'h0, SRVAL_B = 18'h0;
    parameter         RAM_MODE = "TDP";
    parameter integer READ_WIDTH_A = 0, READ_WIDTH_B = 0, WRITE_WIDTH_A = 0, WRITE_WIDTH_B = 0;
    parameter         WRITE_MODE_A = "WRITE_FIRST", WRITE_MODE_B = "WRITE_FIRST";
    parameter [255:0] INITP_00 = 0, INITP_01 = 0, INITP_02 = 0, INITP_03 = 0,
                      INITP_04 = 0, INITP_05 = 0, INITP_06 = 0, INITP_07 = 0;
    parameter [255:0] INIT_00 = 0, INIT_01 = 0, INIT_02 = 0, INIT_03 = 0, INIT_04 = 0,
        INIT_05 = 0, INIT_06 = 0, INIT_07 = 0, INIT_08 = 0, INIT_09 = 0, INIT_0A = 0,
        INIT_0B = 0, INIT_0C = 0, INIT_0D = 0, INIT_0E = 0, INIT_0F = 0, INIT_10 = 0,
        INIT_11 = 0, INIT_12 = 0, INIT_13 = 0, INIT_14 = 0, INIT_15 = 0, INIT_16 = 0,
        INIT_17 = 0, INIT_18 = 0, INIT_19 = 0, INIT_1A = 0, INIT_1B = 0, INIT_1C = 0,
        INIT_1D = 0, INIT_1E = 0, INIT_1F = 0, INIT_20 = 0, INIT_21 = 0, INIT_22 = 0,
        INIT_23 = 0, INIT_24 = 0, INIT_25 = 0, INIT_26 = 0, INIT_27 = 0, INIT_28 = 0,
        INIT_29 = 0, INIT_2A = 0, INIT_2B = 0, INIT_2C = 0, INIT_2D = 0, INIT_2E = 0,
        INIT_2F = 0, INIT_30 = 0, INIT_31 = 0, INIT_32 = 0, INIT_33 = 0, INIT_34 = 0,
        INIT_35 = 0, INIT_36 = 0, INIT_37 = 0, INIT_38 = 0, INIT_39 = 0, INIT_3A = 0,
        INIT_3B = 0, INIT_3C = 0, INIT_3D = 0, INIT_3E = 0, INIT_3F = 0;

    reg [16383:0] mem;      // data bits
    reg [2047:0]  memp;     // parity bits

    initial begin
        mem = {INIT_3F, INIT_3E, INIT_3D, INIT_3C, INIT_3B, INIT_3A, INIT_39, INIT_38,
               INIT_37, INIT_36, INIT_35, INIT_34, INIT_33, INIT_32, INIT_31, INIT_30,
               INIT_2F, INIT_2E, INIT_2D, INIT_2C, INIT_2B, INIT_2A, INIT_29, INIT_28,
               INIT_27, INIT_26, INIT_25, INIT_24, INIT_23, INIT_22, INIT_21, INIT_20,
               INIT_1F, INIT_1E, INIT_1D, INIT_1C, INIT_1B, INIT_1A, INIT_19, INIT_18,
               INIT_17, INIT_16, INIT_15, INIT_14, INIT_13, INIT_12, INIT_11, INIT_10,
               INIT_0F, INIT_0E, INIT_0D, INIT_0C, INIT_0B, INIT_0A, INIT_09, INIT_08,
               INIT_07, INIT_06, INIT_05, INIT_04, INIT_03, INIT_02, INIT_01, INIT_00};
        memp = {INITP_07, INITP_06, INITP_05, INITP_04, INITP_03, INITP_02, INITP_01, INITP_00};
        if (RAM_MODE != "TDP" || DOA_REG != 0 || DOB_REG != 0) begin
            $display("ramb18e1_model: unsupported configuration");
            $finish;
        end
    end

    // byte lanes: lane 0 is always used, lane 1 only by 18-bit ports
    wire [10:0] byte_a = ADDRARDADDR[13:3];
    wire [10:0] byte_b = ADDRBWRADDR[13:3];

    always @(posedge CLKARDCLK) if (ENARDEN) begin
        if (READ_WIDTH_A == 9) begin
            DOADO   <= {8'h00, mem[byte_a*8 +: 8]};
            DOPADOP <= {1'b0, memp[byte_a]};
        end else if (READ_WIDTH_A == 18) begin
            DOADO   <= mem[{byte_a[10:1], 1'b0}*8 +: 16];
            DOPADOP <= memp[{byte_a[10:1], 1'b0} +: 2];
        end
        if (WRITE_WIDTH_A == 9 && WEA[0]) begin
            mem[byte_a*8 +: 8] <= DIADI[7:0];
            memp[byte_a]       <= DIPADIP[0];
        end else if (WRITE_WIDTH_A == 18) begin
            if (WEA[0]) begin
                mem[{byte_a[10:1], 1'b0}*8 +: 8] <= DIADI[7:0];
                memp[{byte_a[10:1], 1'b0}]       <= DIPADIP[0];
            end
            if (WEA[1]) begin
                mem[{byte_a[10:1], 1'b1}*8 +: 8] <= DIADI[15:8];
                memp[{byte_a[10:1], 1'b1}]       <= DIPADIP[1];
            end
        end
    end

    always @(posedge CLKBWRCLK) if (ENBWREN) begin
        if (READ_WIDTH_B == 9) begin
            DOBDO   <= {8'h00, mem[byte_b*8 +: 8]};
            DOPBDOP <= {1'b0, memp[byte_b]};
        end else if (READ_WIDTH_B == 18) begin
            DOBDO   <= mem[{byte_b[10:1], 1'b0}*8 +: 16];
            DOPBDOP <= memp[{byte_b[10:1], 1'b0} +: 2];
        end
        if (WRITE_WIDTH_B == 9 && WEBWE[0]) begin
            mem[byte_b*8 +: 8] <= DIBDI[7:0];
            memp[byte_b]       <= DIPBDIP[0];
        end else if (WRITE_WIDTH_B == 18) begin
            if (WEBWE[0]) begin
                mem[{byte_b[10:1], 1'b0}*8 +: 8] <= DIBDI[7:0];
                memp[{byte_b[10:1], 1'b0}]       <= DIPBDIP[0];
            end
            if (WEBWE[1]) begin
                mem[{byte_b[10:1], 1'b1}*8 +: 8] <= DIBDI[15:8];
                memp[{byte_b[10:1], 1'b1}]       <= DIPBDIP[1];
            end
        end
    end
endmodule
