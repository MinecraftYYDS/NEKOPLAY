---------------------------- MODULE Downloads ----------------------------
(* Downloads：单首歌的下载 / 取消 / 重新下载。
   主线程：download(id) 在 active 里加上 id 并送进队列；cancel(id) 从 active 移掉，
           若正在下这首就 running?.cancel()。
   下载线程：从队列取一个，不在 active 里就跳过；否则记下 runningId，再 running = launch { runOne }。
   runOne 结束时（成功、失败、取消）finally { finished(id) } 把 id 从 active 移掉。
   取消是协作式的：runOne 末尾的歌词请求包在 runCatching 里，取消会被吞掉，下载照样记为完成，
   所以被取消的 runOne 可能以「取消」或「完成」两种方式结束。

   Fixed = TRUE 模拟修正版：
   - 每次下载请求有序号 seq，取消就作废当前序号，重新下载换新号
   - 下载线程在锁里检查序号并建好（不启动的）任务，取消在同一把锁里，所以不会落空
   - 落账（记为已下载）在锁里确认序号仍有效，否则删文件
   - finished 只清理自己那次请求

   性质：
   - CancelHonored：用户最后一次操作是取消，就不该在取消之后多出一首已下载
   - NoLostRequest：用户最后一次操作是下载，下载线程空闲、队列空的时候，这首应该已经下好 *)
EXTENDS Naturals, Sequences

CONSTANTS MaxOps, Fixed

VARIABLES active, req, seq, queue, worker, cur, runningSet, cancelReq, items, intent, addedAfterCancel, ops

vars == <<active, req, seq, queue, worker, cur, runningSet, cancelReq, items, intent, addedAfterCancel, ops>>

Init == /\ active = FALSE /\ req = 0 /\ seq = 0 /\ queue = <<>> /\ worker = "idle" /\ cur = 0 /\ runningSet = FALSE
        /\ cancelReq = FALSE /\ items = FALSE /\ intent = "none" /\ addedAfterCancel = FALSE /\ ops = 0

\* 这首歌当前是否「在下载中」：原版看 active，修正版看有效序号
Pending == IF Fixed THEN req # 0 ELSE active

Download == /\ ops < MaxOps /\ ~items /\ ~Pending
            /\ seq' = seq + 1 /\ req' = seq + 1
            /\ active' = TRUE /\ queue' = Append(queue, seq + 1) /\ intent' = "download" /\ ops' = ops + 1
            /\ UNCHANGED <<worker, cur, runningSet, cancelReq, items, addedAfterCancel>>

Cancel == /\ ops < MaxOps /\ intent = "download"
          /\ active' = FALSE /\ req' = 0 /\ intent' = "cancel" /\ ops' = ops + 1
          \* 原版：记下 runningId、running 还没赋值时，running?.cancel() 落空
          /\ cancelReq' = IF worker # "idle" /\ cur = req /\ runningSet THEN TRUE ELSE cancelReq
          /\ UNCHANGED <<seq, queue, worker, cur, runningSet, items, addedAfterCancel>>

Pick == /\ worker = "idle" /\ queue # <<>>
        /\ queue' = Tail(queue)
        /\ LET s == Head(queue) IN
             IF (IF Fixed THEN req = s ELSE active)
               THEN worker' = "picked" /\ cur' = s /\ runningSet' = Fixed  \* 修正版在锁里同时建好任务
               ELSE UNCHANGED <<worker, cur, runningSet>>
        /\ UNCHANGED <<active, req, seq, cancelReq, items, intent, addedAfterCancel, ops>>

Launch == /\ worker = "picked"
          /\ worker' = "running" /\ runningSet' = TRUE
          /\ UNCHANGED <<active, req, seq, queue, cur, cancelReq, items, intent, addedAfterCancel, ops>>

\* runOne 结束：ok = 下载完成（没被取消，或取消被歌词那步吞掉）
Finish(ok) == /\ worker = "running"
              /\ ok \/ cancelReq
              /\ LET commit == ok /\ (~Fixed \/ req = cur) IN
                   /\ items' = (items \/ commit)
                   /\ addedAfterCancel' = (addedAfterCancel \/ (commit /\ intent = "cancel"))
              \* finished：原版无条件清掉 active；修正版只清理自己这次请求
              /\ IF Fixed
                   THEN /\ req' = IF req = cur THEN 0 ELSE req
                        /\ active' = (req # cur /\ req # 0)
                   ELSE /\ active' = FALSE /\ UNCHANGED req
              /\ worker' = "idle" /\ runningSet' = FALSE /\ cur' = 0 /\ cancelReq' = FALSE
              /\ UNCHANGED <<seq, queue, intent, ops>>

Next == Download \/ Cancel \/ Pick \/ Launch \/ Finish(TRUE) \/ Finish(FALSE)

Spec == Init /\ [][Next]_vars

CancelHonored == ~addedAfterCancel
NoLostRequest == (intent = "download" /\ worker = "idle" /\ queue = <<>>) => items
=============================================================================
