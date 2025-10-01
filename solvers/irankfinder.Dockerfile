# Slim CLI-only iRankFinder image (no EasyInterface web / no apache).
#
# iRankFinder (Doménech & Genaim) and its python stack (pplpy, pyLPi,
# genericparser, pyRankFinder) were pinned to the 2018-2020 era. Two upstream
# install paths are bit-rotted today, so this Dockerfile works around both:
#
#   1. installer/install_externals.sh builds PPL 1.2 from a dead bugseng URL
#      (now returns HTML) -> we apt-install distro PPL 1.2 instead.
#   2. installer/install_modules.sh uses pip's --process-dependency-links
#      (removed in pip 19) which is incompatible with the manylinux2014 wheels
#      modern packages ship -> we use a modern pip (20.3.4, last good for
#      py3.6) and install every dependency EXPLICITLY rather than via that flag.
#
# Base ubuntu:18.04 = Python 3.6, the era the pinned stack (Cython 0.28.2,
# gmpy2 2.1.0a0) actually compiles on.
#
# Build (from repo root):
#   docker build -t bcterm-irankfinder -f solvers/irankfinder.Dockerfile solvers/irankfinder
# Smoke test:
#   docker run --rm bcterm-irankfinder --help
# Invocation (IRankFinderProver mounts the .its into /work):
#   docker run --rm -v /abs/dir:/work bcterm-irankfinder /work/system.its
FROM ubuntu:18.04

ENV DEBIAN_FRONTEND=noninteractive
ENV TOOLS_HOME=/opt/tools

# Toolchain + GMP/MPFR/MPC + distro PPL 1.2 (replaces the dead source build).
RUN apt-get -y update && apt-get -y install --no-install-recommends \
        git wget ca-certificates make tar gzip \
        build-essential clang m4 pkg-config \
        python3 python3-dev python3-pip python3-setuptools \
        libgmp-dev libmpfr-dev libmpc-dev graphviz \
        libppl-dev libppl-c-dev \
 && rm -rf /var/lib/apt/lists/*

# Modern pip/setuptools for py3.6 (manylinux2014 wheels).
RUN python3 -m pip install --no-cache-dir --upgrade "pip==20.3.4" "setuptools<51" wheel

# Pinned numeric stack (install_externals' install_dependencies block).
# z3 pinned to the last release shipping cp36 wheels.
# cysignals pinned pre-1.11: 1.11+ uses Cython-3 `noexcept` syntax in its .pxd,
# which pplpy then fails to cimport under the pinned Cython 0.28.2.
RUN python3 -m pip install --no-cache-dir "Cython==0.28.2" "cysignals==1.10.3" "z3-solver==4.8.9.0" \
 && python3 -m pip install --no-cache-dir \
        "git+https://github.com/aleaxit/gmpy.git@gmpy2-2.1.0a0#egg=gmpy2"

# EasyInterface output language (imported by pyRankFinder for result emission).
RUN git clone --quiet --depth 1 -b develop https://github.com/abstools/easyinterface.git /tmp/ei \
 && python3 -m pip install --no-cache-dir /tmp/ei/outputlanguage/python \
 && rm -rf /tmp/ei

# iRankFinder modules, installed directly from source (no --process-dependency-links).
RUN python3 -m pip install --no-cache-dir "git+https://github.com/jesusjda/pplpy.git" \
 && python3 -m pip install --no-cache-dir "git+https://github.com/jesusjda/pyLPi.git" \
 && python3 -m pip install --no-cache-dir "git+https://github.com/jesusjda/pyParser.git#egg=genericparser" \
 && python3 -m pip install --no-cache-dir "git+https://github.com/jesusjda/pyRankFinder.git#egg=pytermination"

# The CLI driver scripts (pyRankFinder ships these at repo root, not in the wheel).
RUN mkdir -p ${TOOLS_HOME}/pyRankFinder \
 && wget -q -O ${TOOLS_HOME}/pyRankFinder/irankfinder.py \
        https://raw.githubusercontent.com/jesusjda/pyRankFinder/master/irankfinder.py \
 && wget -q -O ${TOOLS_HOME}/pyRankFinder/CFRefinement.py \
        https://raw.githubusercontent.com/jesusjda/pyRankFinder/master/CFRefinement.py

ENTRYPOINT ["python3", "/opt/tools/pyRankFinder/irankfinder.py"]
