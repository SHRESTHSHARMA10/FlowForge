export function elapsed(start,end,now) {
  const ms = Math.max(0,(end ? Date.parse(end) : now)-Date.parse(start))
  if(ms<1000) return ms+' ms'
  if(ms<60000) return (ms/1000).toFixed(1)+' s'
  return Math.floor(ms/60000)+'m '+Math.floor(ms/1000%60)+'s'
}

export function taskState(step,now) {
  if(step.state!=='READY' || !step.attempt_count) return step.state
  return Date.parse(step.available_at)>now ? 'BACKOFF' : 'RETRY READY'
}

export function history(run) {
  const keys = new Map(run.steps.map(s=>[s.id,s.step_key]))
  return run.attempts.map(a=>({...a,task:keys.get(a.step_id),state:a.outcome||'RUNNING'})).reverse()
}

export function fleet(workers) {
  const live=workers.filter(w=>w.online)
  return {online:live.length,slots:live.reduce((n,w)=>n+w.capacity,0),
          busy:live.reduce((n,w)=>n+w.active_leases,0)}
}

export async function snapshot(read,page,state,id) {
  const [metrics,workers,runs]=await Promise.all([
    read('/metrics'),read('/workers'),read('/runs?page='+page+'&size=10'+(state?'&state='+state:''))
  ])
  const selected=runs.find(r=>r.id===id) || runs[0]
  const run=selected ? await read('/runs/'+selected.id) : null
  return {metrics,workers,runs,run,now:Date.now()}
}
