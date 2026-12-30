# Bitstream for the Cmod A7-35T with the open-source flow:
#   Yosys -> nextpnr-xilinx -> prjxray (fasm2frames, xc7frames2bit)
#
# The defaults match an openXC7 toolchain installation
# (https://github.com/openXC7). Override the variables below if your tools
# live elsewhere, e.g. when built from source:
#
#   make NEXTPNR=/src/nextpnr-xilinx/nextpnr-xilinx \
#        PRJXRAY_DB=/src/nextpnr-xilinx/xilinx/external/prjxray-db \
#        BBAEXPORT=/src/nextpnr-xilinx/xilinx/python/bbaexport.py \
#        BBASM=/src/nextpnr-xilinx/bbasm \
#        FASM2FRAMES="python3 /src/prjxray/utils/fasm2frames.py" \
#        FRAMES2BIT=/src/prjxray/build/tools/xc7frames2bit

PART        ?= xc7a35tcpg236-1
PREFIX      ?= /snap/openxc7/current
NEXTPNR     ?= nextpnr-xilinx
PRJXRAY_DB  ?= $(PREFIX)/opt/nextpnr-xilinx/external/prjxray-db
BBAEXPORT   ?= $(PREFIX)/opt/nextpnr-xilinx/python/bbaexport.py
BBASM       ?= bbasm
PYPY        ?= pypy3
FASM2FRAMES ?= fasm2frames
FRAMES2BIT  ?= xc7frames2bit
# 48 MHz comes from an MMCM. CLK_HZ=12000000 BAUD=3000000 does without it.
CLK_HZ      ?= 48000000
BAUD        ?= 12000000
XDC         ?= cmod_a7.xdc
SEED        ?= 1

# -nosrl below: Yosys 0.33 loses the clock enable when it turns an enabled
# shift register into an SRL16E. `make test-gate` in the top directory checks
# the netlist this Makefile produces.

ROOT  := ../..
BUILD := $(ROOT)/build/cmod_a7
CHIPDB ?= $(BUILD)/$(PART).bin
TOP   := cmod_a7_uart_top
SRCS  := $(wildcard $(ROOT)/rtl/*.v) $(wildcard rtl/*.v)

.PHONY: all synth prog clean
all: $(BUILD)/top.bit
synth: $(BUILD)/top.json

SYNTH = synth_xilinx -flatten -abc9 -nosrl -arch xc7

$(BUILD)/top.json: $(SRCS) $(ROOT)/rtl/gamma_srgb.vh
	mkdir -p $(BUILD)
	yosys -q -l $(BUILD)/synth.log -p "read_verilog -I$(ROOT)/rtl $(SRCS); \
		chparam -set CLK_HZ $(CLK_HZ) -set BAUD $(BAUD) $(TOP); \
		$(SYNTH) -top $(TOP); \
		write_json $@; write_verilog -noattr $(BUILD)/top_synth.v"

# netlist of the ISP alone, for tb/run_tests.py --gate
$(BUILD)/isp_top_synth.v: $(SRCS) $(ROOT)/rtl/gamma_srgb.vh
	mkdir -p $(BUILD)
	yosys -q -l $(BUILD)/synth_isp_top.log -p "read_verilog -I$(ROOT)/rtl $(wildcard $(ROOT)/rtl/*.v); \
		$(SYNTH) -top isp_top; write_verilog -noattr $@"

# device database for nextpnr, generated once per part (a few minutes)
$(CHIPDB):
	mkdir -p $(dir $@)
	$(PYPY) $(BBAEXPORT) --device $(PART) --bba $(basename $@).bba
	$(BBASM) -l $(basename $@).bba $@
	rm -f $(basename $@).bba

$(BUILD)/top.fasm: $(BUILD)/top.json $(XDC) $(CHIPDB)
	$(NEXTPNR) --chipdb $(CHIPDB) --xdc $(XDC) --json $< --fasm $@ \
		--seed $(SEED) -l $(BUILD)/pnr.log -q

$(BUILD)/top.bit: $(BUILD)/top.fasm
	$(FASM2FRAMES) --part $(PART) --db-root $(PRJXRAY_DB)/artix7 $< > $(BUILD)/top.frames
	$(FRAMES2BIT) --part_file $(PRJXRAY_DB)/artix7/$(PART)/part.yaml --part_name $(PART) \
		--frm_file $(BUILD)/top.frames --output_file $@
	@grep "Max frequency" $(BUILD)/pnr.log | tail -1

prog: $(BUILD)/top.bit           ## load into the FPGA (volatile)
	openFPGALoader -b cmoda7_35t $<

clean:
	rm -rf $(BUILD)
