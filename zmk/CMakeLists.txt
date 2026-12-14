cmake_minimum_required(VERSION 3.20.0)

# protocol.c has no Zephyr dependency on purpose: it compiles on a host so
# tests/ can pin the wire format without a board.
zephyr_library()
zephyr_library_sources(src/protocol.c)

# bridge.c is the firmware half: GATT service, typing pump, second advertising
# set. It only exists in a ZMK build.
if(CONFIG_ZMK_BLE)
  zephyr_library_sources(src/bridge.c)
  zephyr_include_directories(include)

  # ZMK keeps its own headers private to the app target, so a module that calls
  # into ZMK has to name the directory. Found relative to Zephyr inside a ZMK
  # workspace; fail loudly if this is not a ZMK build.
  set(ZMK_APP_INCLUDE ${ZEPHYR_BASE}/../app/include)
  if(NOT EXISTS ${ZMK_APP_INCLUDE}/zmk/hid.h)
    message(FATAL_ERROR "bridge module needs the ZMK app headers; "
                        "${ZMK_APP_INCLUDE} does not look like a ZMK tree")
  endif()
  zephyr_include_directories(${ZMK_APP_INCLUDE})
endif()
