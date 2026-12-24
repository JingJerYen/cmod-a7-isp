// SPDX-License-Identifier: MIT
// Defective pixel correction on the Bayer mosaic.
//
// The eight nearest same-colour neighbours (distance 2) are examined. A pixel
// is defective when it lies more than `cfg_thr` above the largest or below the
// smallest neighbour. It is then replaced by the mean of the opposite pair of
// neighbours that agree best (vertical, horizontal, two diagonals).
`default_nettype none
module isp_dpc #(
    parameter BITS  = 10,
    parameter CW    = 12,
    parameter LB_AW = 10
) (
    input  wire            clk,
    input  wire            rst,
    input  wire [CW-1:0]   cfg_width,
    input  wire [CW-1:0]   cfg_height,
    input  wire            cfg_en,
    input  wire [BITS-1:0] cfg_thr,
    input  wire            in_valid,
    input  wire            in_sof,
    input  wire [BITS-1:0] in_data,
    output reg             out_valid,
    output reg             out_sof,
    output reg  [BITS-1:0] out_data
);
    wire               w_valid, w_sof;
    wire [25*BITS-1:0] w;
    isp_window5x5 #(.DW(BITS), .CW(CW), .LB_AW(LB_AW)) u_win (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_height(cfg_height),
        .in_valid(in_valid), .in_sof(in_sof), .in_data(in_data),
        .out_valid(w_valid), .out_sof(w_sof), .out_x(), .out_y(), .out_win(w)
    );

    `define DPC_W(r, c) w[((r)*5+(c))*BITS +: BITS]
    wire [BITS-1:0] p   = `DPC_W(2, 2);
    wire [BITS-1:0] nul = `DPC_W(0, 0);
    wire [BITS-1:0] nu  = `DPC_W(0, 2);
    wire [BITS-1:0] nur = `DPC_W(0, 4);
    wire [BITS-1:0] nl  = `DPC_W(2, 0);
    wire [BITS-1:0] nr  = `DPC_W(2, 4);
    wire [BITS-1:0] ndl = `DPC_W(4, 0);
    wire [BITS-1:0] nd  = `DPC_W(4, 2);
    wire [BITS-1:0] ndr = `DPC_W(4, 4);
    `undef DPC_W

    function [BITS-1:0] fmax; input [BITS-1:0] a, b; fmax = (a > b) ? a : b; endfunction
    function [BITS-1:0] fmin; input [BITS-1:0] a, b; fmin = (a < b) ? a : b; endfunction
    function [BITS-1:0] fabs; input [BITS-1:0] a, b; fabs = (a > b) ? a - b : b - a; endfunction
    function [BITS-1:0] favg;
        input [BITS-1:0] a, b;
        reg [BITS:0] s;
        begin
            s = {1'b0, a} + {1'b0, b} + 1'b1;
            favg = s[BITS:1];
        end
    endfunction

    // ------------------------------------------------------------- stage 1
    reg             s1_valid, s1_sof;
    reg [BITS-1:0]  s1_p, s1_max, s1_min;
    reg [BITS-1:0]  s1_dv, s1_dh, s1_d1, s1_d2;
    reg [BITS-1:0]  s1_av, s1_ah, s1_a1, s1_a2;

    always @(posedge clk) begin
        if (rst) begin
            s1_valid <= 1'b0;
            s1_sof   <= 1'b0;
        end else begin
            s1_valid <= w_valid;
            s1_sof   <= w_sof;
        end
        s1_p   <= p;
        s1_max <= fmax(fmax(fmax(nul, nu), fmax(nur, nl)), fmax(fmax(nr, ndl), fmax(nd, ndr)));
        s1_min <= fmin(fmin(fmin(nul, nu), fmin(nur, nl)), fmin(fmin(nr, ndl), fmin(nd, ndr)));
        s1_dv  <= fabs(nu,  nd);   s1_av <= favg(nu,  nd);
        s1_dh  <= fabs(nl,  nr);   s1_ah <= favg(nl,  nr);
        s1_d1  <= fabs(nul, ndr);  s1_a1 <= favg(nul, ndr);
        s1_d2  <= fabs(nur, ndl);  s1_a2 <= favg(nur, ndl);
    end

    // ------------------------------------------------------------- stage 2
    wire hot  = {1'b0, s1_p} > ({1'b0, s1_max} + {1'b0, cfg_thr});
    wire dead = ({1'b0, s1_p} + {1'b0, cfg_thr}) < {1'b0, s1_min};

    reg [BITS-1:0] best_d, best_a;
    always @* begin
        best_d = s1_dv; best_a = s1_av;
        if (s1_dh < best_d) begin best_d = s1_dh; best_a = s1_ah; end
        if (s1_d1 < best_d) begin best_d = s1_d1; best_a = s1_a1; end
        if (s1_d2 < best_d) begin best_d = s1_d2; best_a = s1_a2; end
    end

    always @(posedge clk) begin
        if (rst) begin
            out_valid <= 1'b0;
            out_sof   <= 1'b0;
        end else begin
            out_valid <= s1_valid;
            out_sof   <= s1_sof;
        end
        out_data <= (cfg_en && (hot || dead)) ? best_a : s1_p;
    end
endmodule
`default_nettype wire
