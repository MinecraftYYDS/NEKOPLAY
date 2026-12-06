---------------------------- MODULE Downloads ----------------------------
(* Downloads：单首歌的下载 / 取消 / 重新下载。
   主线程：download(id) 在 active 里加上 id 并送进队列；cancel(id) 从 active 移掉，
           若 runningId = id 就 running?.cancel()。
   下载线程：从队列取一个，不在 active 里就跳过；否则 runningId = id，再 running = launch { runOne }。
   runOne 结束时（成功、失败、取消）finally { finished(id) } 把 id 从 active 移掉。
   取消是协作式的：runOne 末尾的歌词请求包在 runCatching 里，取消会被吞掉，下载照样记为完成，
   所以被取消的 runOne 可能以「取消」或「完成」两种方式结束。

   性质：
   - CancelHonored：用户最后一次操作是取消，就不该在取消之后多出一首已下载
   - NoLostRequest：用户最后一次操作是下载，下载线程空闲、队列空的时候，这首应该已经下好 *)
EXTENDS Naturals, Sequences

CONSTANTS MaxOps

VARIABLES active, queue, worker, runningId, running, cancelReq, items, intent, addedAfterCancel, ops

vars == <<active, queue, worker, runningId, running, cancelReq, items, intent, addedAfterCancel, ops>>

Init == /\ active = FALSE /\ queue = 0 /\ worker = "idle" /\ runningId = FALSE /\ running = FALSE
        /\ cancelReq = FALSE /\ items = FALSE /\ intent = "none" /\ addedAfterCancel = FALSE /\ ops = 0

\* queue 只记排队的份数（只有一首歌）
Download == /\ ops < MaxOps /\ ~items /\ ~active
            /\ active' = TRUE /\ queue' = queue + 1 /\ intent' = "download" /\ ops' = ops + 1
            /\ UNCHANGED <<worker, runningId, running, cancelReq, items, addedAfterCancel>>

Cancel == /\ ops < MaxOps /\ intent = "download"
          /\ active' = FALSE /\ intent' = "cancel" /\ ops' = ops + 1
          \* runningId 已设、running 还没赋值时，running?.cancel() 什么也不做
          /\ cancelReq' = IF runningId /\ running THEN TRUE ELSE cancelReq
          /\ UNCHANGED <<queue, worker, runningId, running, items, addedAfterCancel>>

\* 下载线程取队头
Pick == /\ worker = "idle" /\ queue > 0
        /\ queue' = queue - 1
        /\ IF active THEN worker' = "picked" /\ runningId' = TRUE ELSE UNCHANGED <<worker, runningId>>
        /\ UNCHANGED <<active, running, cancelReq, items, intent, addedAfterCancel, ops>>

Launch == /\ worker = "picked"
          /\ worker' = "running" /\ running' = TRUE
          /\ UNCHANGED <<active, queue, runningId, cancelReq, items, intent, addedAfterCancel, ops>>

\* runOne 结束：没被取消就下好；被取消了可能在歌词那步被吞掉，照样下好
Finish(ok) == /\ worker = "running"
              /\ ok \/ cancelReq
              /\ ~ok => cancelReq
              /\ items' = (items \/ ok)
              /\ addedAfterCancel' = (addedAfterCancel \/ (ok /\ intent = "cancel"))
              /\ active' = FALSE  \* finished(id)
              /\ worker' = "idle" /\ running' = FALSE /\ runningId' = FALSE /\ cancelReq' = FALSE
              /\ UNCHANGED <<queue, intent, ops>>

Next == Download \/ Cancel \/ Pick \/ Launch \/ Finish(TRUE) \/ Finish(FALSE)

Spec == Init /\ [][Next]_vars

CancelHonored == ~addedAfterCancel
NoLostRequest == (intent = "download" /\ worker = "idle" /\ queue = 0) => items
=============================================================================
