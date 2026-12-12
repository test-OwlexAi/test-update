cmake_minimum_required(VERSION 3.22.1)

project(owlexai LANGUAGES C)

# The terminal's pseudo-terminal (PTY) helper from Termux (see java/com/termux/NOTICE.md).
add_library(termux SHARED termux.c)
target_link_libraries(termux log)
