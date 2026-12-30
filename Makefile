# Simulation needs Icarus Verilog and Python 3 with numpy (Pillow for the demo).
# With Vivado installed, "make test SIM=xsim" uses its simulator instead.
# The bitstream flow lives in boards/cmod_a7.

RTL := $(wildcard rtl/*.v)
SIM ?= icarus

.PHONY: test test-core test-uart test-web test-gate lint demo bit clean

test: test-core test-uart

test-core:                      ## isp_top against the bit-exact model
	python3 tb/run_tests.py --sim $(SIM)

test-uart:                      ## the Cmod A7 design through its UART pins
	python3 tb/run_uart_test.py --sim $(SIM)

test-web:                       ## the browser viewer's model and protocol code (needs Node.js)
	python3 tb/check_js_model.py
	node --test web/test/link.test.mjs

test-gate:                      ## both suites on the synthesised netlists (slow, ~15 min)
	$(MAKE) -C boards/cmod_a7 synth ../../build/cmod_a7/isp_top_synth.v
	python3 tb/run_tests.py --gate build/cmod_a7/isp_top_synth.v
	python3 tb/run_uart_test.py --gate build/cmod_a7/top_synth.v

lint:
	verilator --lint-only -Wall -Wno-DECLFILENAME -Wno-PINCONNECTEMPTY -Wno-UNUSEDSIGNAL \
		-Wno-UNUSEDPARAM -Wno-WIDTHEXPAND -Wno-WIDTHTRUNC -Wno-BLKSEQ \
		-Irtl $(RTL) boards/cmod_a7/rtl/*.v --top-module cmod_a7_uart_top

demo:                           ## IMG=photo.jpg make demo
	python3 tools/demo.py $(IMG) -o build/demo.png --rtl

bit:
	$(MAKE) -C boards/cmod_a7

clean:
	rm -rf build
