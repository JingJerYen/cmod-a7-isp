// SPDX-License-Identifier: MIT
// ISP pipeline: Bayer RAW in, RGB888 (or YCbCr 4:4:4) out.
//
//   raw -> BLC -> DPC -> WB (+AWB) -> demosaic -> CCM -> gamma -> CSC -> gate
//
// Stream protocol (input and output): `valid` qualifies a pixel, `sof` marks
// the first pixel of a frame. Pixels arrive in raster order; there is no
// back-pressure and no blanking requirement. Frame size comes from
// cfg_width / cfg_height, which must be stable while frames are flowing.
//
// The output lags the input by 4 lines + 4 pixels (plus ~20 clock cycles), so
// the tail of a frame leaves while the head of the next one arrives. To get
// the tail of a final frame out, push at least 4*width + 8 further pixels
// without sof; they are not forwarded.
`default_nettype none
module isp_core #(
    parameter BITS  = 10,     // raw sample width (gamma_srgb.vh must match)
    parameter CW    = 12,     // coordinate width
    parameter LB_AW = 10      // line buffer address width: max width 2^LB_AW
) (
    input  wire              clk,
    input  wire              rst,

    // static configuration
    input  wire [CW-1:0]     cfg_width,
    input  wire [CW-1:0]     cfg_height,
    input  wire [1:0]        cfg_bayer,      // 0 RGGB, 1 GRBG, 2 GBRG, 3 BGGR
    input  wire [BITS-1:0]   cfg_blc_r,
    input  wire [BITS-1:0]   cfg_blc_gr,
    input  wire [BITS-1:0]   cfg_blc_gb,
    input  wire [BITS-1:0]   cfg_blc_b,
    input  wire              cfg_dpc_en,
    input  wire [BITS-1:0]   cfg_dpc_thr,
    input  wire              cfg_awb_en,
    input  wire [11:0]       cfg_gain_r,     // U4.8
    input  wire [11:0]       cfg_gain_g,
    input  wire [11:0]       cfg_gain_b,
    input  wire              cfg_ccm_en,
    input  wire [9*12-1:0]   cfg_ccm,        // S3.8, row-major
    input  wire              cfg_gamma_en,
    input  wire              cfg_csc_en,     // 1: output YCbCr instead of RGB

    // gamma table write port
    input  wire              gamma_we,
    input  wire [BITS-1:0]   gamma_addr,
    input  wire [7:0]        gamma_data,

    // statistics
    output wire [11:0]       stat_gain_r,
    output wire [11:0]       stat_gain_b,
    output wire [31:0]       stat_sum_r,
    output wire [31:0]       stat_sum_g,
    output wire [31:0]       stat_sum_b,
    output wire              stat_valid,

    // pixel streams
    input  wire              in_valid,
    input  wire              in_sof,
    input  wire [BITS-1:0]   in_data,
    output wire              out_valid,
    output wire              out_sof,
    output wire [23:0]       out_data        // {R,G,B} or {Y,Cb,Cr}
);
    wire              blc_valid, blc_sof;
    wire [BITS-1:0]   blc_data;
    isp_blc #(.BITS(BITS), .CW(CW)) u_blc (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_bayer(cfg_bayer),
        .cfg_blc_r(cfg_blc_r), .cfg_blc_gr(cfg_blc_gr),
        .cfg_blc_gb(cfg_blc_gb), .cfg_blc_b(cfg_blc_b),
        .in_valid(in_valid), .in_sof(in_sof), .in_data(in_data),
        .out_valid(blc_valid), .out_sof(blc_sof), .out_data(blc_data)
    );

    wire              dpc_valid, dpc_sof;
    wire [BITS-1:0]   dpc_data;
    isp_dpc #(.BITS(BITS), .CW(CW), .LB_AW(LB_AW)) u_dpc (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_height(cfg_height),
        .cfg_en(cfg_dpc_en), .cfg_thr(cfg_dpc_thr),
        .in_valid(blc_valid), .in_sof(blc_sof), .in_data(blc_data),
        .out_valid(dpc_valid), .out_sof(dpc_sof), .out_data(dpc_data)
    );

    wire              wb_valid, wb_sof;
    wire [BITS-1:0]   wb_data;
    isp_wb #(.BITS(BITS), .CW(CW)) u_wb (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_bayer(cfg_bayer),
        .gain_r(stat_gain_r), .gain_g(cfg_gain_g), .gain_b(stat_gain_b),
        .in_valid(dpc_valid), .in_sof(dpc_sof), .in_data(dpc_data),
        .out_valid(wb_valid), .out_sof(wb_sof), .out_data(wb_data)
    );

    isp_awb #(.BITS(BITS), .CW(CW)) u_awb (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_height(cfg_height),
        .cfg_bayer(cfg_bayer), .cfg_awb_en(cfg_awb_en),
        .cfg_gain_r(cfg_gain_r), .cfg_gain_b(cfg_gain_b),
        .in_valid(wb_valid), .in_sof(wb_sof), .in_data(wb_data),
        .gain_r(stat_gain_r), .gain_b(stat_gain_b),
        .stat_sum_r(stat_sum_r), .stat_sum_g(stat_sum_g), .stat_sum_b(stat_sum_b),
        .stat_valid(stat_valid)
    );

    wire              dm_valid, dm_sof;
    wire [3*BITS-1:0] dm_data;
    isp_demosaic #(.BITS(BITS), .CW(CW), .LB_AW(LB_AW)) u_demosaic (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_height(cfg_height),
        .cfg_bayer(cfg_bayer),
        .in_valid(wb_valid), .in_sof(wb_sof), .in_data(wb_data),
        .out_valid(dm_valid), .out_sof(dm_sof), .out_data(dm_data)
    );

    wire              ccm_valid, ccm_sof;
    wire [3*BITS-1:0] ccm_data;
    isp_ccm #(.BITS(BITS)) u_ccm (
        .clk(clk), .rst(rst), .cfg_en(cfg_ccm_en), .cfg_ccm(cfg_ccm),
        .in_valid(dm_valid), .in_sof(dm_sof), .in_data(dm_data),
        .out_valid(ccm_valid), .out_sof(ccm_sof), .out_data(ccm_data)
    );

    wire              gam_valid, gam_sof;
    wire [23:0]       gam_data;
    isp_gamma #(.BITS(BITS)) u_gamma (
        .clk(clk), .rst(rst), .cfg_en(cfg_gamma_en),
        .lut_we(gamma_we), .lut_addr(gamma_addr), .lut_data(gamma_data),
        .in_valid(ccm_valid), .in_sof(ccm_sof), .in_data(ccm_data),
        .out_valid(gam_valid), .out_sof(gam_sof), .out_data(gam_data)
    );

    wire              csc_valid, csc_sof;
    wire [23:0]       csc_data;
    isp_csc u_csc (
        .clk(clk), .rst(rst), .cfg_en(cfg_csc_en),
        .in_valid(gam_valid), .in_sof(gam_sof), .in_data(gam_data),
        .out_valid(csc_valid), .out_sof(csc_sof), .out_data(csc_data)
    );

    isp_frame_gate #(.DW(24), .CW(CW)) u_gate (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_height(cfg_height),
        .in_valid(csc_valid), .in_sof(csc_sof), .in_data(csc_data),
        .out_valid(out_valid), .out_sof(out_sof), .out_data(out_data)
    );
endmodule
`default_nettype wire
