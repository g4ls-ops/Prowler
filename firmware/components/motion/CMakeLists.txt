idf_component_register(SRCS "motion.c" "body.c" INCLUDE_DIRS "include")
target_compile_options(${COMPONENT_LIB} PRIVATE -O2)
