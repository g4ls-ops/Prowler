SAN ?=
CFLAGS = -std=gnu11 -O3 -Wall -Wextra -Werror $(SAN) -I../../firmware/components/motion/include
run: test_motion
	./test_motion
test_motion: test_motion.c ../../firmware/components/motion/motion.c
	$(CC) $(CFLAGS) -o $@ $^ -lm
clean:
	rm -f test_motion
