cmake_minimum_required(VERSION 3.20.0)

# The frame codec has no Zephyr dependency on purpose: it compiles on a host so
# tests/ can pin the wire format without a board.
zephyr_library()
zephyr_library_sources(src/protocol.c)
