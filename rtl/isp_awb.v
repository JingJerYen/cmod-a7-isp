// SPDX-License-Identifier: MIT
// Grey-world statistics and automatic white balance loop.
//
// The module watches the white-balanced mosaic and sums R, G and B over each
// frame. With cfg_awb_en = 1 the R and B gains are nudged once per frame so
// that their sums converge on the green sum (proportional control, loop gain
// 1/8..1/4, no divider). With cfg_awb_en = 0 the gains follow cfg_gain_r/b,
// which are therefore also the starting point when the loop is switched on.
//
// Timing contract (bit-exact with model/isp_model.py):
//   * stat_sum_* are latched one cycle after the last pixel of a frame.
//   * the loop runs on the first pixel of the following frame, so statistics
//     of frame N take effect on frame N+2.
`default_nettype none
module isp_awb #(
    parameter BITS = 10,
    parameter CW   = 12
) (
    input  wire            clk,
    input  wire            rst,
    input  wire [CW-1:0]   cfg_width,
    input  wire [CW-1:0]   cfg_height,
    input  wire [1:0]      cfg_bayer,
    input  wire            cfg_awb_en,
    input  wire [11:0]     cfg_gain_r,
    input  wire [11:0]     cfg_gain_b,
    input  wire            in_valid,     // stream after white balance
    input  wire            in_sof,
    input  wire [BITS-1:0] in_data,
    output reg  [11:0]     gain_r,
    output reg  [11:0]     gain_b,
    output reg  [31:0]     stat_sum_r,
    output reg  [31:0]     stat_sum_g,
    output reg  [31:0]     stat_sum_b,
    output reg             stat_valid    // pulses when stat_sum_* update
);
    wire [CW-1:0] x, y;
    wire          last_col;
    isp_xy #(.CW(CW)) u_xy (
        .clk(clk), .rst(rst), .cfg_width(cfg_width),
        .valid(in_valid), .sof(in_sof), .x(x), .y(y), .last_col(last_col)
    );

    wire px   = x[0] ^ cfg_bayer[0];
    wire py   = y[0] ^ cfg_bayer[1];
    wire is_r = ~px & ~py;
    wire is_b =  px &  py;
    wire is_g =  px ^  py;
    wire last = last_col && (y == cfg_height - 1'b1);

    reg [31:0] acc_r, acc_g, acc_b;
    reg        frame_end;

    // ------------------------------------------------------------ control FSM
    reg  [2:0]         step;
    reg  [31:0]        sg;
    reg  [5:0]         msb;
    reg  signed [32:0] dr, db;
    reg  signed [10:0] er, eb;

    function [5:0] f_msb;
        input [31:0] v;
        integer i;
        begin
            f_msb = 6'd0;
            for (i = 0; i < 32; i = i + 1)
                if (v[i]) f_msb = i[5:0];
        end
    endfunction

    // error in units of 1/128 .. 1/256 of the green sum, limited to [-512, 255]
    function signed [10:0] f_err;
        input signed [32:0] d;
        input [5:0]         m;
        reg signed [32:0]   s;
        begin
            s = d >>> (m - 6'd7);
            if (m < 6'd7)        f_err = 11'sd0;
            else if (s < -512)   f_err = -11'sd512;
            else                 f_err = s[10:0];
        end
    endfunction

    function [11:0] f_update;
        input [11:0]        g;
        input signed [10:0] e;
        reg signed [23:0]   prod;
        reg signed [13:0]   delta;
        reg signed [13:0]   sum;
        begin
            prod  = $signed({1'b0, g}) * e;
            delta = prod >>> 10;
            if (delta == 0 && e > 0) delta = 14'sd1;
            sum = $signed({2'b00, g}) + delta;
            if (sum < 14'sd64)         f_update = 12'd64;
            else if (sum > 14'sd4095)  f_update = 12'd4095;
            else                       f_update = sum[11:0];
        end
    endfunction

    always @(posedge clk) begin
        if (rst) begin
            acc_r      <= 32'd0;
            acc_g      <= 32'd0;
            acc_b      <= 32'd0;
            stat_sum_r <= 32'd0;
            stat_sum_g <= 32'd0;
            stat_sum_b <= 32'd0;
            stat_valid <= 1'b0;
            frame_end  <= 1'b0;
            step       <= 3'd0;
            gain_r     <= cfg_gain_r;      // the loop starts from the manual gains
            gain_b     <= cfg_gain_b;
        end else begin
            // -------- accumulate
            frame_end <= in_valid & last;
            if (in_valid) begin
                if (in_sof) begin
                    acc_r <= is_r ? {{(32-BITS){1'b0}}, in_data} : 32'd0;
                    acc_g <= is_g ? {{(32-BITS){1'b0}}, in_data} : 32'd0;
                    acc_b <= is_b ? {{(32-BITS){1'b0}}, in_data} : 32'd0;
                end else begin
                    if (is_r) acc_r <= acc_r + in_data;
                    if (is_g) acc_g <= acc_g + in_data;
                    if (is_b) acc_b <= acc_b + in_data;
                end
            end
            stat_valid <= frame_end;
            if (frame_end) begin
                stat_sum_r <= acc_r;
                stat_sum_g <= acc_g;
                stat_sum_b <= acc_b;
            end

            // -------- once per frame gain update, spread over a few cycles
            case (step)
                3'd0: if (in_valid && in_sof) step <= 3'd1;
                3'd1: begin               // stat_sum_* of the previous frame are settled now
                          sg   <= {1'b0, stat_sum_g[31:1]};
                          step <= 3'd2;
                      end
                3'd2: begin
                          msb  <= f_msb(sg);
                          dr   <= $signed({1'b0, sg}) - $signed({1'b0, stat_sum_r});
                          db   <= $signed({1'b0, sg}) - $signed({1'b0, stat_sum_b});
                          step <= 3'd3;
                      end
                3'd3: begin
                          er   <= f_err(dr, msb);
                          eb   <= f_err(db, msb);
                          step <= 3'd4;
                      end
                3'd4: begin
                          if (cfg_awb_en) begin
                              gain_r <= f_update(gain_r, er);
                              gain_b <= f_update(gain_b, eb);
                          end
                          step <= 3'd0;
                      end
                default: step <= 3'd0;
            endcase

            if (!cfg_awb_en) begin
                gain_r <= cfg_gain_r;
                gain_b <= cfg_gain_b;
            end
        end
    end
endmodule
`default_nettype wire
