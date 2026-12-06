--------------------------- MODULE OverlaySession ---------------------------
(* PluginOverlayRuntime.OverlaySession：layout(ctx) 的触发、取消与求值。
   trigger(r)：取消上一个求值协程，按 initPending 决定上报 init 还是 r，launch 新协程。
   协程跑在单线程调度器上（limitedParallelism(1)，先进先出）。
   evaluate：开始前已取消就不执行；src.call 是阻塞调用，取消打断不了；
            调用返回后 ensureActive()，被取消就丢弃结果；否则 initPending = FALSE 并显示结果。
   脚本本身总是成功（这里只看并发，不看脚本错误）。

   性质：
   - NoFallback：取消永远不会被记成失败
   - FirstIsInit：插件第一次被显示的结果是 init
   - SettlesOnLast：全部协程结束后，显示的是最后一次触发所上报的原因 *)
EXTENDS Naturals, Sequences

CONSTANTS MaxTriggers, Reasons, PreFix
\* PreFix = TRUE 模拟 8046b7a 之前：catch (Throwable) 把取消也当成脚本异常，直接降级

VARIABLES jobs, reasonOf, cancelled, runq, busy, initPending, shown, firstShown, failures, n, cur

vars == <<jobs, reasonOf, cancelled, runq, busy, initPending, shown, firstShown, failures, n, cur>>
Jobs == 1..MaxTriggers

Init == /\ jobs = [j \in Jobs |-> "none"] /\ reasonOf = [j \in Jobs |-> "none"] /\ cancelled = [j \in Jobs |-> FALSE]
        /\ runq = <<>> /\ busy = 0 /\ initPending = TRUE /\ shown = "none" /\ firstShown = "none"
        /\ failures = 0 /\ n = 0 /\ cur = 0

Trigger(r) == /\ n < MaxTriggers
              /\ n' = n + 1 /\ cur' = n + 1
              /\ cancelled' = IF cur = 0 THEN cancelled ELSE [cancelled EXCEPT ![cur] = TRUE]
              /\ reasonOf' = [reasonOf EXCEPT ![n + 1] = IF initPending THEN "init" ELSE r]
              /\ jobs' = [jobs EXCEPT ![n + 1] = "queued"]
              /\ runq' = Append(runq, n + 1)
              /\ UNCHANGED <<busy, initPending, shown, firstShown, failures>>

\* 调度器取队头：已取消的不执行
Dispatch == /\ busy = 0 /\ runq # <<>>
            /\ LET j == Head(runq) IN
                 /\ runq' = Tail(runq)
                 /\ IF cancelled[j] THEN jobs' = [jobs EXCEPT ![j] = "done"] /\ busy' = 0
                                    ELSE jobs' = [jobs EXCEPT ![j] = "calling"] /\ busy' = j
            /\ UNCHANGED <<reasonOf, cancelled, initPending, shown, firstShown, failures, n, cur>>

\* 脚本调用返回，ensureActive
Return == /\ busy # 0
          /\ LET j == busy IN
               /\ jobs' = [jobs EXCEPT ![j] = "done"]
               /\ IF cancelled[j]
                    THEN /\ UNCHANGED <<initPending, shown, firstShown>>
                         /\ failures' = IF PreFix THEN 3 ELSE failures
                    ELSE /\ initPending' = FALSE /\ shown' = reasonOf[j]
                         /\ firstShown' = IF firstShown = "none" THEN reasonOf[j] ELSE firstShown
          /\ busy' = 0
          /\ ~cancelled[busy] => UNCHANGED failures
          /\ UNCHANGED <<reasonOf, cancelled, runq, n, cur>>

Next == (\E r \in Reasons : Trigger(r)) \/ Dispatch \/ Return

Spec == Init /\ [][Next]_vars

NoFallback == failures = 0
FirstIsInit == firstShown \in {"none", "init"}
AllDone == n > 0 /\ \A j \in 1..n : jobs[j] = "done"
SettlesOnLast == AllDone => shown = reasonOf[n]
=============================================================================
