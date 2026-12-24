// SPDX-License-Identifier: MIT
// isp_core plus its register file. The register bus is a plain synchronous
// write strobe and a combinational read; any bridge (UART, SPI, AXI-Lite, a
// soft CPU ...) can drive it. See docs/registers.md for the map.
`default_nettype none
module isp_top #(
    parameter BITS       = 10,
    parameter CW         = 12,
    parameter LB_AW      = 10,
    parameter DEF_WIDTH  = 640,
    parameter DEF_HEIGHT = 480
) (
    input  wire            clk,
    input  wire            rst,

    input  wire            reg_we,
    input  wire [7:0]      reg_addr,
    input  wire [15:0]     reg_wdata,
    output reg  [15:0]     reg_rdata,
    input  wire [15:0]     ext_status,     // board-level flags, read at 0x30

    input  wire            in_valid,
    input  wire            in_sof,
    input  wire [BITS-1:0] in_data,
    output wire            out_valid,
    output wire            out_sof,
    output wire [23:0]     out_data
);
    localparam [15:0] ID      = 16'hA715;
    localparam [15:0] VERSION = 16'h0100;

    localparam A_ID      = 8'h00, A_VERSION = 8'h01, A_CTRL   = 8'h02,
               A_WIDTH   = 8'h03, A_HEIGHT  = 8'h04,
               A_BLC_R   = 8'h05, A_BLC_GR  = 8'h06, A_BLC_GB = 8'h07, A_BLC_B = 8'h08,
               A_DPC_THR = 8'h09,
               A_GAIN_R  = 8'h0A, A_GAIN_G  = 8'h0B, A_GAIN_B = 8'h0C,
               A_CCM     = 8'h10,                       // 0x10 .. 0x18
               A_GAM_ADDR = 8'h20, A_GAM_DATA = 8'h21,
               A_STATUS  = 8'h30, A_AWB_R   = 8'h31, A_AWB_B  = 8'h32,
               A_SUM_R_L = 8'h34, A_SUM_R_H = 8'h35,
               A_SUM_G_L = 8'h36, A_SUM_G_H = 8'h37,
               A_SUM_B_L = 8'h38, A_SUM_B_H = 8'h39,
               A_RESET   = 8'h3F;

    reg [6:0]      r_ctrl;
    reg [CW-1:0]   r_width, r_height;
    reg [BITS-1:0] r_blc_r, r_blc_gr, r_blc_gb, r_blc_b, r_dpc_thr;
    reg [11:0]     r_gain_r, r_gain_g, r_gain_b;
    reg [11:0]     r_ccm [0:8];
    reg [BITS-1:0] r_gam_addr;
    reg            gam_we;
    reg [7:0]      gam_data;
    reg [BITS-1:0] gam_waddr;
    reg            soft_rst;

    wire [11:0] stat_gain_r, stat_gain_b;
    wire [31:0] stat_sum_r, stat_sum_g, stat_sum_b;

    wire [3:0] ccm_idx = reg_addr[3:0];
    wire       ccm_sel = (reg_addr[7:4] == 4'h1) && (ccm_idx <= 4'd8);

    integer i;
    always @(posedge clk) begin
        gam_we   <= 1'b0;
        soft_rst <= 1'b0;
        if (rst) begin
            r_ctrl    <= 7'b0110100;           // dpc, ccm, gamma on; RGGB
            r_width   <= DEF_WIDTH;
            r_height  <= DEF_HEIGHT;
            r_blc_r   <= {BITS{1'b0}};
            r_blc_gr  <= {BITS{1'b0}};
            r_blc_gb  <= {BITS{1'b0}};
            r_blc_b   <= {BITS{1'b0}};
            r_dpc_thr <= 48;
            r_gain_r  <= 12'd256;
            r_gain_g  <= 12'd256;
            r_gain_b  <= 12'd256;
            for (i = 0; i < 9; i = i + 1)
                r_ccm[i] <= (i % 4 == 0) ? 12'd256 : 12'd0;
            r_gam_addr <= {BITS{1'b0}};
            soft_rst   <= 1'b1;
        end else if (reg_we) begin
            case (reg_addr)
                A_CTRL:     r_ctrl    <= reg_wdata[6:0];
                A_WIDTH:    r_width   <= reg_wdata[CW-1:0];
                A_HEIGHT:   r_height  <= reg_wdata[CW-1:0];
                A_BLC_R:    r_blc_r   <= reg_wdata[BITS-1:0];
                A_BLC_GR:   r_blc_gr  <= reg_wdata[BITS-1:0];
                A_BLC_GB:   r_blc_gb  <= reg_wdata[BITS-1:0];
                A_BLC_B:    r_blc_b   <= reg_wdata[BITS-1:0];
                A_DPC_THR:  r_dpc_thr <= reg_wdata[BITS-1:0];
                A_GAIN_R:   r_gain_r  <= reg_wdata[11:0];
                A_GAIN_G:   r_gain_g  <= reg_wdata[11:0];
                A_GAIN_B:   r_gain_b  <= reg_wdata[11:0];
                A_GAM_ADDR: r_gam_addr <= reg_wdata[BITS-1:0];
                A_GAM_DATA: begin
                    gam_we     <= 1'b1;
                    gam_waddr  <= r_gam_addr;
                    gam_data   <= reg_wdata[7:0];
                    r_gam_addr <= r_gam_addr + 1'b1;
                end
                A_RESET:    soft_rst <= 1'b1;
                default: ;
            endcase
            if (ccm_sel) r_ccm[ccm_idx] <= reg_wdata[11:0];
        end
    end

    always @* begin
        reg_rdata = 16'h0000;
        case (reg_addr)
            A_ID:       reg_rdata = ID;
            A_VERSION:  reg_rdata = VERSION;
            A_CTRL:     reg_rdata = {9'd0, r_ctrl};
            A_WIDTH:    reg_rdata = {{(16-CW){1'b0}}, r_width};
            A_HEIGHT:   reg_rdata = {{(16-CW){1'b0}}, r_height};
            A_BLC_R:    reg_rdata = {{(16-BITS){1'b0}}, r_blc_r};
            A_BLC_GR:   reg_rdata = {{(16-BITS){1'b0}}, r_blc_gr};
            A_BLC_GB:   reg_rdata = {{(16-BITS){1'b0}}, r_blc_gb};
            A_BLC_B:    reg_rdata = {{(16-BITS){1'b0}}, r_blc_b};
            A_DPC_THR:  reg_rdata = {{(16-BITS){1'b0}}, r_dpc_thr};
            A_GAIN_R:   reg_rdata = {4'd0, r_gain_r};
            A_GAIN_G:   reg_rdata = {4'd0, r_gain_g};
            A_GAIN_B:   reg_rdata = {4'd0, r_gain_b};
            A_GAM_ADDR: reg_rdata = {{(16-BITS){1'b0}}, r_gam_addr};
            A_STATUS:   reg_rdata = ext_status;
            A_AWB_R:    reg_rdata = {4'd0, stat_gain_r};
            A_AWB_B:    reg_rdata = {4'd0, stat_gain_b};
            A_SUM_R_L:  reg_rdata = stat_sum_r[15:0];
            A_SUM_R_H:  reg_rdata = stat_sum_r[31:16];
            A_SUM_G_L:  reg_rdata = stat_sum_g[15:0];
            A_SUM_G_H:  reg_rdata = stat_sum_g[31:16];
            A_SUM_B_L:  reg_rdata = stat_sum_b[15:0];
            A_SUM_B_H:  reg_rdata = stat_sum_b[31:16];
            default: if (ccm_sel) reg_rdata = {{4{r_ccm[ccm_idx][11]}}, r_ccm[ccm_idx]};
        endcase
    end

    wire [9*12-1:0] ccm_flat = {r_ccm[8], r_ccm[7], r_ccm[6], r_ccm[5], r_ccm[4],
                                r_ccm[3], r_ccm[2], r_ccm[1], r_ccm[0]};

    isp_core #(.BITS(BITS), .CW(CW), .LB_AW(LB_AW)) u_core (
        .clk(clk), .rst(soft_rst),
        .cfg_width(r_width), .cfg_height(r_height), .cfg_bayer(r_ctrl[1:0]),
        .cfg_blc_r(r_blc_r), .cfg_blc_gr(r_blc_gr), .cfg_blc_gb(r_blc_gb), .cfg_blc_b(r_blc_b),
        .cfg_dpc_en(r_ctrl[2]), .cfg_dpc_thr(r_dpc_thr),
        .cfg_awb_en(r_ctrl[3]),
        .cfg_gain_r(r_gain_r), .cfg_gain_g(r_gain_g), .cfg_gain_b(r_gain_b),
        .cfg_ccm_en(r_ctrl[4]), .cfg_ccm(ccm_flat),
        .cfg_gamma_en(r_ctrl[5]), .cfg_csc_en(r_ctrl[6]),
        .gamma_we(gam_we), .gamma_addr(gam_waddr), .gamma_data(gam_data),
        .stat_gain_r(stat_gain_r), .stat_gain_b(stat_gain_b),
        .stat_sum_r(stat_sum_r), .stat_sum_g(stat_sum_g), .stat_sum_b(stat_sum_b),
        .stat_valid(),
        .in_valid(in_valid), .in_sof(in_sof), .in_data(in_data),
        .out_valid(out_valid), .out_sof(out_sof), .out_data(out_data)
    );
endmodule
`default_nettype wire
