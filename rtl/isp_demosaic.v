// SPDX-License-Identifier: MIT
// Demosaic: Malvar-He-Cutler 5x5 linear interpolation ("High-quality linear
// interpolation for demosaicing of Bayer-patterned color images", ICASSP 2004).
// All kernels are scaled by 16 so that only shifts and adds are needed.
// Output is {R, G, B}, each BITS wide.
`default_nettype none
module isp_demosaic #(
    parameter BITS  = 10,
    parameter CW    = 12,
    parameter LB_AW = 10
) (
    input  wire              clk,
    input  wire              rst,
    input  wire [CW-1:0]     cfg_width,
    input  wire [CW-1:0]     cfg_height,
    input  wire [1:0]        cfg_bayer,
    input  wire              in_valid,
    input  wire              in_sof,
    input  wire [BITS-1:0]   in_data,
    output reg               out_valid,
    output reg               out_sof,
    output reg  [3*BITS-1:0] out_data
);
    localparam SW = BITS + 7;                  // signed working width

    wire               w_valid, w_sof;
    wire [CW-1:0]      w_x, w_y;
    wire [25*BITS-1:0] w;
    isp_window5x5 #(.DW(BITS), .CW(CW), .LB_AW(LB_AW)) u_win (
        .clk(clk), .rst(rst), .cfg_width(cfg_width), .cfg_height(cfg_height),
        .in_valid(in_valid), .in_sof(in_sof), .in_data(in_data),
        .out_valid(w_valid), .out_sof(w_sof), .out_x(w_x), .out_y(w_y), .out_win(w)
    );

    `define DM_W(r, c) {{(SW-BITS){1'b0}}, w[((r)*5+(c))*BITS +: BITS]}
    // ------------------------------------------------------------- stage 1
    reg                 s1_valid, s1_sof, s1_px, s1_py;
    reg signed [SW-1:0] s1_p, s1_ns1, s1_ew1, s1_diag, s1_ns2, s1_ew2;

    always @(posedge clk) begin
        if (rst) begin
            s1_valid <= 1'b0;
            s1_sof   <= 1'b0;
        end else begin
            s1_valid <= w_valid;
            s1_sof   <= w_sof;
        end
        s1_px   <= w_x[0] ^ cfg_bayer[0];
        s1_py   <= w_y[0] ^ cfg_bayer[1];
        s1_p    <= `DM_W(2, 2);
        s1_ns1  <= `DM_W(1, 2) + `DM_W(3, 2);
        s1_ew1  <= `DM_W(2, 1) + `DM_W(2, 3);
        s1_diag <= `DM_W(1, 1) + `DM_W(1, 3) + `DM_W(3, 1) + `DM_W(3, 3);
        s1_ns2  <= `DM_W(0, 2) + `DM_W(4, 2);
        s1_ew2  <= `DM_W(2, 0) + `DM_W(2, 4);
    end
    `undef DM_W

    // ------------------------------------------------------------- stage 2
    // green at a red/blue site
    wire signed [SW-1:0] k_g = (s1_p <<< 3) + ((s1_ns1 + s1_ew1) <<< 2)
                             - ((s1_ns2 + s1_ew2) <<< 1) + 8;
    // red/blue at a green site whose left/right neighbours have that colour
    wire signed [SW-1:0] k_h = (s1_p <<< 3) + (s1_p <<< 1) + (s1_ew1 <<< 3)
                             - (s1_diag <<< 1) - (s1_ew2 <<< 1) + s1_ns2 + 8;
    // red/blue at a green site whose up/down neighbours have that colour
    wire signed [SW-1:0] k_v = (s1_p <<< 3) + (s1_p <<< 1) + (s1_ns1 <<< 3)
                             - (s1_diag <<< 1) - (s1_ns2 <<< 1) + s1_ew2 + 8;
    // red at a blue site and blue at a red site
    wire signed [SW-1:0] k_o = (s1_p <<< 3) + (s1_p <<< 2) + (s1_diag <<< 2)
                             - ((s1_ns2 + s1_ew2) <<< 1) - (s1_ns2 + s1_ew2) + 8;

    function [BITS-1:0] clamp;
        input signed [SW-1:0] v;
        reg signed [SW-1:0] s;
        begin
            s = v >>> 4;
            if (s < 0)                       clamp = {BITS{1'b0}};
            else if (|s[SW-2:BITS])          clamp = {BITS{1'b1}};
            else                             clamp = s[BITS-1:0];
        end
    endfunction

    wire [BITS-1:0] c_p = s1_p[BITS-1:0];
    wire [BITS-1:0] c_g = clamp(k_g);
    wire [BITS-1:0] c_h = clamp(k_h);
    wire [BITS-1:0] c_v = clamp(k_v);
    wire [BITS-1:0] c_o = clamp(k_o);

    always @(posedge clk) begin
        if (rst) begin
            out_valid <= 1'b0;
            out_sof   <= 1'b0;
        end else begin
            out_valid <= s1_valid;
            out_sof   <= s1_sof;
        end
        case ({s1_py, s1_px})
            2'b00: out_data <= {c_p, c_g, c_o};     // red site
            2'b01: out_data <= {c_h, c_p, c_v};     // green in a red row
            2'b10: out_data <= {c_v, c_p, c_h};     // green in a blue row
            2'b11: out_data <= {c_o, c_g, c_p};     // blue site
        endcase
    end
endmodule
`default_nettype wire
