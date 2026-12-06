---------------------------- MODULE QueueSave ----------------------------
(* Store.writeTracks：同一个列表文件的保存。
   每次保存先 cancel 上一个写入协程，再 launch 新协程；协程里 writeLock.withLock { 写文件 }。
   要验证的性质：所有协程都结束后，磁盘上是最后一次保存的快照。

   建模依据（kotlinx.coroutines）：
   - 协程在开始执行前被取消，就不执行函数体
   - Mutex.lock 在锁空闲时走 tryLock 快速路径，不检查取消；只有排队等锁时取消才会生效
   - 进了锁以后的文件写入是阻塞 IO，取消打断不了
   CheckInLock = TRUE 时模拟修正版：拿到锁后先 ensureActive() 再写。 *)
EXTENDS Naturals

CONSTANTS MaxSaves, CheckInLock

VARIABLES file, lock, st, cancelled, cur, n

Jobs == 1..MaxSaves
vars == <<file, lock, st, cancelled, cur, n>>

Init == /\ file = 0 /\ lock = 0 /\ n = 0 /\ cur = 0
        /\ st = [j \in Jobs |-> "none"] /\ cancelled = [j \in Jobs |-> FALSE]

\* 主线程：保存一次快照（版本号 = 第几次保存）
Save == /\ n < MaxSaves
        /\ n' = n + 1
        /\ st' = [st EXCEPT ![n + 1] = "new"]
        /\ cancelled' = IF cur = 0 THEN cancelled ELSE [cancelled EXCEPT ![cur] = TRUE]
        /\ cur' = n + 1
        /\ UNCHANGED <<file, lock>>

\* 协程被调度：开始前已取消就直接结束
Start(j) == /\ st[j] = "new"
            /\ st' = [st EXCEPT ![j] = IF cancelled[j] THEN "done" ELSE "started"]
            /\ UNCHANGED <<file, lock, cancelled, cur, n>>

\* 锁空闲：快速路径直接拿到，不看取消
Acquire(j) == /\ st[j] = "started" /\ lock = 0
              /\ lock' = j /\ st' = [st EXCEPT ![j] = "inlock"]
              /\ UNCHANGED <<file, cancelled, cur, n>>

\* 排队等锁时被取消
DropWaiting(j) == /\ st[j] = "started" /\ lock # 0 /\ cancelled[j]
                  /\ st' = [st EXCEPT ![j] = "done"]
                  /\ UNCHANGED <<file, lock, cancelled, cur, n>>

Write(j) == /\ st[j] = "inlock"
            /\ file' = IF CheckInLock /\ cancelled[j] THEN file ELSE j
            /\ lock' = 0 /\ st' = [st EXCEPT ![j] = "done"]
            /\ UNCHANGED <<cancelled, cur, n>>

Next == Save \/ \E j \in Jobs : Start(j) \/ Acquire(j) \/ DropWaiting(j) \/ Write(j)

Spec == Init /\ [][Next]_vars

\* 全部协程结束后，文件里是最后一次保存
AllDone == n > 0 /\ \A j \in 1..n : st[j] = "done"
LastSnapshotWins == AllDone => file = n
=============================================================================
