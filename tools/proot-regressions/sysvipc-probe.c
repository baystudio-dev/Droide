/* "filter CMD...": run CMD with System V IPC trapped, as in an Android app.
 * No argument: share memory, a semaphore and a message between two processes. */
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <sys/ipc.h>
#include <sys/msg.h>
#include <sys/prctl.h>
#include <sys/sem.h>
#include <sys/shm.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

#define TRAP(name) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_##name, 0, 1), BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP)

static int filter(char **command) {
    struct sock_filter rules[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        TRAP(shmget), TRAP(shmat), TRAP(shmctl), TRAP(shmdt), TRAP(semget), TRAP(semop), TRAP(semctl),
        TRAP(semtimedop), TRAP(msgget), TRAP(msgsnd), TRAP(msgrcv), TRAP(msgctl),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog program = { sizeof(rules) / sizeof(*rules), rules };
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) || prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program)) {
        perror("seccomp");
        return 2;
    }
    execv(command[0], command);
    perror("execv");
    return 2;
}

static int failed(const char *step) {
    perror(step);
    return 1;
}

int main(int argc, char **argv) {
    if (argc > 2 && strcmp(argv[1], "filter") == 0) return filter(argv + 2);
    struct { long type; char text[8]; } message = { 1, "queued" };
    int memory = shmget(IPC_PRIVATE, 1 << 20, IPC_CREAT | 0600);
    if (memory < 0) return failed("shmget");
    int gate = semget(IPC_PRIVATE, 1, IPC_CREAT | 0600);
    if (gate < 0) return failed("semget");
    int queue = msgget(IPC_PRIVATE, IPC_CREAT | 0600);
    if (queue < 0) return failed("msgget");
    char *shared = shmat(memory, NULL, 0);
    if (shared == (void *) -1) return failed("shmat");
    pid_t child = fork();
    if (child < 0) return failed("fork");
    if (child == 0) {
        struct sembuf open_gate = { 0, 1, 0 };
        char *own = shmat(memory, NULL, 0);
        if (own == (void *) -1) _exit(failed("child shmat"));
        strcpy(own + (1 << 20) - 8, "shared");
        if (msgsnd(queue, &message, sizeof(message.text), 0)) _exit(failed("msgsnd"));
        _exit(semop(gate, &open_gate, 1) ? failed("child semop") : 0);
    }
    struct sembuf wait_gate = { 0, -1, 0 };
    memset(message.text, 0, sizeof(message.text));
    if (semop(gate, &wait_gate, 1)) return failed("semop");
    if (msgrcv(queue, &message, sizeof(message.text), 0, 0) < 0) return failed("msgrcv");
    int status = 0;
    waitpid(child, &status, 0);
    printf("%s %s %d\n", shared + (1 << 20) - 8, message.text, status);
    if (shmdt(shared) || shmctl(memory, IPC_RMID, NULL)) return failed("shmctl");
    if (semctl(gate, 0, IPC_RMID) || msgctl(queue, IPC_RMID, NULL)) return failed("IPC_RMID");
    return 0;
}
