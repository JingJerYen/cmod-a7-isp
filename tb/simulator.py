# SPDX-License-Identifier: MIT
"""Simulator back ends shared by run_tests.py and run_uart_test.py.

icarus  Icarus Verilog (iverilog + vvp), the default. Netlists are simulated
        with Yosys' Xilinx cell models plus tb/ramb18e1_model.v and
        tb/xilinx_clk_models.v.
xsim    Vivado's simulator (xvlog + xelab + xsim). Netlists are linked against
        Vivado's own unisim library, so this is the one for Vivado netlists; it
        also runs Yosys netlists, which checks tb/ramb18e1_model.v against the
        vendor's RAMB18E1. The tools must be on PATH or under $XILINX_VIVADO/bin.
"""
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BUILD = os.path.join(ROOT, "build", "sim")
SIMULATORS = ("icarus", "xsim")
YOSYS_CELLS = "/usr/share/yosys/xilinx/cells_sim.v"
CLK_MODELS = os.path.join(ROOT, "tb", "xilinx_clk_models.v")


def _fwd(path):
    """Forward slashes everywhere: plusargs and Tcl do not like backslashes."""
    return os.path.abspath(path).replace("\\", "/")


def cells_without_ramb18(cells_path):
    """Yosys' RAMB18E1 is a black box; tb/ramb18e1_model.v replaces it."""
    cells = re.sub(r"\nmodule RAMB18E1 \(.*?\nendmodule", "\n", open(cells_path).read(), flags=re.S)
    out = os.path.join(BUILD, "cells_sim_noramb18.v")
    with open(out, "w") as f:
        f.write(cells)
    return [out, os.path.join(ROOT, "tb", "ramb18e1_model.v")]


def vivado_tool(name):
    """Full path of a Vivado command line tool (a .bat file on Windows)."""
    exe = shutil.which(name)
    if not exe and os.environ.get("XILINX_VIVADO"):
        exe = shutil.which(name, path=os.path.join(os.environ["XILINX_VIVADO"], "bin"))
    if not exe:
        sys.exit("%s not found: put Vivado's bin directory on PATH or set XILINX_VIVADO" % name)
    return exe


def _vivado(cmd, cwd):
    if os.name == "nt":
        # the .bat files split unquoted arguments at "=", so quote every one of them
        cmd = " ".join('"%s"' % a for a in cmd)
    return subprocess.run(cmd, cwd=cwd, capture_output=True, text=True)


def _checked(cmd, cwd):
    res = _vivado(cmd, cwd)
    if res.returncode:
        sys.exit("%s failed:\n%s%s" % (os.path.basename(cmd[0]), res.stdout[-4000:],
                                       res.stderr[-2000:]))


def compile_sim(sim, name, top, sources, include=None, gate=False, cells=YOSYS_CELLS,
                params=None):
    """Build a simulation of testbench `top` and return run(**plusargs) -> console output.

    `gate` says that `sources` hold a synthesised netlist: the testbench is
    compiled with -DGATE and the Xilinx primitives are added. `params` overrides
    parameters of `top`. `sources` start with the testbench: its `timescale
    holds for the files after it that have none.
    """
    params = params or {}
    os.makedirs(BUILD, exist_ok=True)
    if sim == "icarus":
        vvp = os.path.join(BUILD, name + ".vvp")
        cmd = ["iverilog", "-g2005", "-s", top] + (["-DGATE"] if gate else [])
        cmd += ["-P%s.%s=%s" % (top, k, v) for k, v in params.items()]
        cmd += (["-I", include] if include else []) + ["-o", vvp] + list(sources) + [CLK_MODELS]
        subprocess.run(cmd + (cells_without_ramb18(cells) if gate else []), check=True)

        def run(**plusargs):
            res = subprocess.run(["vvp", "-n", vvp] + ["+%s=%s" % kv for kv in plusargs.items()],
                                 capture_output=True, text=True)
            return res.stdout + res.stderr
        return run

    if sim != "xsim":
        raise ValueError("unknown simulator %r" % sim)
    work = os.path.join(BUILD, "xsim_" + name)          # xsim litters its working directory
    os.makedirs(work, exist_ok=True)
    xvlog = vivado_tool("xvlog")
    sources = [_fwd(s) for s in sources]
    tops = [top]
    for kv in params.items():
        tops += ["--generic_top", "%s=%s" % kv]
    if not gate:            # netlists get the vendor's models of the clocking primitives
        sources.append(_fwd(CLK_MODELS))
    else:
        # the unisim models need the global set/reset module; Vivado's netlists bring
        # their own copy, Yosys' do not
        if not any(re.search(r"^\s*module\s+glbl\b", open(s).read(), flags=re.M) for s in sources):
            vivado = os.path.dirname(os.path.dirname(xvlog))
            sources.append(_fwd(os.path.join(vivado, "data", "verilog", "src", "glbl.v")))
        tops += ["glbl", "-L", "unisims_ver"]
    cmd = [xvlog, "--nolog"] + (["-d", "GATE"] if gate else [])
    _checked(cmd + (["-i", _fwd(include)] if include else []) + sources, cwd=work)
    _checked([vivado_tool("xelab"), "--nolog"] + tops + ["-s", name], cwd=work)
    xsim = vivado_tool("xsim")

    def run(**plusargs):
        cmd = [xsim, name, "--nolog", "-R"]
        for kv in plusargs.items():
            cmd += ["-testplusarg", "%s=%s" % kv]
        res = _vivado(cmd, work)
        return res.stdout + res.stderr
    return run
