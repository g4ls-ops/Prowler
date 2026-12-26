SAN ?=
CFLAGS = -std=gnu11 -O3 -fno-math-errno -Wall -Wextra -Werror $(SAN) -I../../firmware/components/motion/include
SRC = ../../firmware/components/motion
run: test_motion test_body
	./test_motion
	./test_body
test_motion: test_motion.c $(SRC)/motion.c
	$(CC) $(CFLAGS) -o $@ $^ -lm
test_body: test_body.c $(SRC)/body.c $(SRC)/motion.c
	$(CC) $(CFLAGS) -o $@ $^ -lm
clean:
	rm -f test_motion test_body
