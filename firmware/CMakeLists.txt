# Prowler firmware: XIAO ESP32-S3 (also on the OUI-SPY board) and XIAO ESP32-C5.
cmake_minimum_required(VERSION 3.16)
# Single source of truth for the firmware version
set(PROJECT_VER "1.1.0")
include($ENV{IDF_PATH}/tools/cmake/project.cmake)
project(prowler)
