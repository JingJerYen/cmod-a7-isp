// SPDX-License-Identifier: MIT
// 5x5 sliding window over a raster-scan {valid, sof} stream.
//
// * Four line delays are kept in one block RAM (4*DW bits wide, 2^LB_AW deep).
// * The window centre lags the input by exactly 2 lines + 2 pixels, counted in
//   valid pixels, so no horizontal or vertical blanking is required: the last
//   two rows of frame N leave while the first two rows of frame N+1 arrive.
// * Borders are handled by reflection without repeating the edge sample
//   (index -1 -> 1, -2 -> 2, W -> W-2 ...), which preserves the Bayer phase.
// * out_win element (row, col), row 0 = top, col 0 = left, sits at
//   out_win[(row*5+col)*DW +: DW]; the centre is element (2,2).
//
// Requires cfg_width >= 4, cfg_height >= 4 and cfg_width <= 2^LB_AW.
`default_nettype none
module isp_reflect5 #(
    parameter W = 10
) (
    input  wire [5*W-1:0] d,     // element i at d[i*W +: W]
    input  wire           a0,    // centre is the first element of the line
    input  wire           a1,    // centre is the second element
    input  wire           z0,    // centre is the last element
    input  wire           z1,    // centre is the second to last element
    output wire [5*W-1:0] q
);
    wire [W-1:0] e0 = d[0*W +: W];
    wire [W-1:0] e1 = d[1*W +: W];
    wire [W-1:0] e2 = d[2*W +: W];
    wire [W-1:0] e3 = d[3*W +: W];
    wire [W-1:0] e4 = d[4*W +: W];
    assign q[0*W +: W] = a0 ? e4 : (a1 ? e2 : e0);
    assign q[1*W +: W] = a0 ? e3 : e1;
    assign q[2*W +: W] = e2;
    assign q[3*W +: W] = z0 ? e1 : e3;
    assign q[4*W +: W] = z0 ? e0 : (z1 ? e2 : e4);
endmodule

module isp_window5x5 #(
    parameter DW    = 10,
    parameter CW    = 12,
    parameter LB_AW = 10
) (
    input  wire             clk,
    input  wire             rst,
    input  wire [CW-1:0]    cfg_width,
    input  wire [CW-1:0]    cfg_height,
    input  wire             in_valid,
    input  wire             in_sof,
    input  wire [DW-1:0]    in_data,
    output reg              out_valid,
    output reg              out_sof,
    output reg  [CW-1:0]    out_x,
    output reg  [CW-1:0]    out_y,
    output reg  [25*DW-1:0] out_win
);
    // ---------------------------------------------------------------- input
    wire [CW-1:0] ix, iy;
    wire          ilast;
    isp_xy #(.CW(CW)) u_xy (
        .clk(clk), .rst(rst), .cfg_width(cfg_width),
        .valid(in_valid), .sof(in_sof), .x(ix), .y(iy), .last_col(ilast)
    );

    // ----------------------------------------------------------- line buffer
    // The RAM is read one pixel ahead so that lb_q is already valid in the
    // cycle the pixel of the same column arrives.
    reg  [4*DW-1:0] lb [0:(1<<LB_AW)-1];
    reg  [4*DW-1:0] lb_q;
    wire [CW-1:0]   x_next  = in_valid ? (ilast ? {CW{1'b0}} : ix + 1'b1) : ix;
    wire [LB_AW-1:0] rd_addr = x_next[LB_AW-1:0];
    wire [LB_AW-1:0] wr_addr = ix[LB_AW-1:0];

    always @(posedge clk) begin
        lb_q <= lb[rd_addr];
        if (in_valid)
            lb[wr_addr] <= {lb_q[3*DW-1:0], in_data};
    end

    // ------------------------------------------------------ window registers
    // row[r] holds line (y - r); inside a row the newest pixel is at the LSBs.
    // `keep` stops synthesis from folding these clock-enabled chains into SRL
    // primitives: Yosys 0.33's xilinx_srl pass drops the clock enable when it
    // does that, which corrupts the window whenever in_valid has gaps.
    (* keep *) reg [5*DW-1:0] row0, row1, row2, row3, row4;
    reg [CW-1:0]   cx, cy;
    reg            started, v1;

    wire centre_sof = (ix == 2) && (iy == 2);
    wire cx_last    = (cx == cfg_width - 1'b1);

    always @(posedge clk) begin
        if (in_valid) begin
            row0 <= {row0[4*DW-1:0], in_data};
            row1 <= {row1[4*DW-1:0], lb_q[0*DW +: DW]};
            row2 <= {row2[4*DW-1:0], lb_q[1*DW +: DW]};
            row3 <= {row3[4*DW-1:0], lb_q[2*DW +: DW]};
            row4 <= {row4[4*DW-1:0], lb_q[3*DW +: DW]};
        end
        if (rst) begin
            cx      <= {CW{1'b0}};
            cy      <= {CW{1'b0}};
            started <= 1'b0;
            v1      <= 1'b0;
        end else begin
            v1 <= in_valid;
            if (in_valid) begin
                if (centre_sof) begin
                    cx      <= {CW{1'b0}};
                    cy      <= {CW{1'b0}};
                    started <= 1'b1;
                end else if (cx_last) begin
                    cx <= {CW{1'b0}};
                    cy <= cy + 1'b1;
                end else begin
                    cx <= cx + 1'b1;
                end
            end
        end
    end

    // -------------------------------------------------------- border reflect
    // Re-order to "element 0 = left / top" before reflecting.
    function [5*DW-1:0] flip5;
        input [5*DW-1:0] v;
        integer i;
        begin
            for (i = 0; i < 5; i = i + 1)
                flip5[i*DW +: DW] = v[(4-i)*DW +: DW];
        end
    endfunction

    wire l0 = (cx == 0);
    wire l1 = (cx == 1);
    wire r0 = cx_last;
    wire r1 = (cx == cfg_width - 2'd2);
    wire t0 = (cy == 0);
    wire t1 = (cy == 1);
    wire b0 = (cy == cfg_height - 1'b1);
    wire b1 = (cy == cfg_height - 2'd2);

    wire [5*DW-1:0] h0, h1, h2, h3, h4;        // h0 = top line (y-4)
    isp_reflect5 #(.W(DW)) u_h0 (.d(flip5(row4)), .a0(l0), .a1(l1), .z0(r0), .z1(r1), .q(h0));
    isp_reflect5 #(.W(DW)) u_h1 (.d(flip5(row3)), .a0(l0), .a1(l1), .z0(r0), .z1(r1), .q(h1));
    isp_reflect5 #(.W(DW)) u_h2 (.d(flip5(row2)), .a0(l0), .a1(l1), .z0(r0), .z1(r1), .q(h2));
    isp_reflect5 #(.W(DW)) u_h3 (.d(flip5(row1)), .a0(l0), .a1(l1), .z0(r0), .z1(r1), .q(h3));
    isp_reflect5 #(.W(DW)) u_h4 (.d(flip5(row0)), .a0(l0), .a1(l1), .z0(r0), .z1(r1), .q(h4));

    wire [25*DW-1:0] win;
    isp_reflect5 #(.W(5*DW)) u_v (.d({h4, h3, h2, h1, h0}),
                                  .a0(t0), .a1(t1), .z0(b0), .z1(b1), .q(win));

    always @(posedge clk) begin
        if (rst) begin
            out_valid <= 1'b0;
            out_sof   <= 1'b0;
        end else begin
            out_valid <= v1 & started;
            out_sof   <= v1 & started & l0 & t0;
        end
        out_x   <= cx;
        out_y   <= cy;
        out_win <= win;
    end
endmodule
`default_nettype wire
