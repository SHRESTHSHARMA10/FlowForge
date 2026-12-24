import React,{useEffect,useState} from 'react'
import {createRoot} from 'react-dom/client'
import {elapsed,taskState,history,fleet,snapshot} from './model.js'

const time=v=>new Date(v).toLocaleString(undefined,{month:'short',day:'numeric',hour:'2-digit',minute:'2-digit',second:'2-digit'})
const Id=({id})=><code title={id}>{id?.slice(0,8)||'—'}</code>
const Status=({value})=><span className={'tag '+value.split(' ')[0]}>{value.toLowerCase()}</span>

function Detail({run,now}) {
  if(!run) return <article className="empty">Select a workflow run to inspect its tasks.</article>
  const attempts=history(run)
  const done=run.steps.filter(s=>s.state==='SUCCEEDED').length
  return <article>
    <div className="row"><h2>{run.name}</h2><Status value={run.state}/></div>
    <small>Run <Id id={run.id}/> · {time(run.created_at)} · {elapsed(run.created_at,run.finished_at,now)}</small>
    <div className="row section"><h3>Tasks</h3><small>{done} of {run.steps.length} succeeded</small></div>
    <progress value={done} max={run.steps.length}/>
    <div className="scroll"><table><thead><tr><th>Task</th><th>Status</th><th>Attempts</th><th>Worker</th></tr></thead>
    <tbody>{run.steps.map(s=><tr key={s.id}><td>{s.step_key}</td><td><Status value={taskState(s,now)}/></td>
      <td>{s.attempt_count} / {s.max_attempts}</td><td><Id id={s.worker_id}/></td></tr>)}</tbody></table></div>
    <h3 className="section">Attempt history</h3>
    {!attempts.length && <p>No attempts recorded yet.</p>}
    {attempts.map(a=><div className="event" key={a.step_id+':'+a.attempt_number}>
      <div className="row"><strong>{a.task} · {a.attempt_number>1?'Retry '+(a.attempt_number-1):'First attempt'}</strong>
      <Status value={a.state}/></div>
      <small>{time(a.started_at)} · {elapsed(a.started_at,a.ended_at,now)} · Worker <Id id={a.worker_id}/></small>
      {a.error && <div className="error">{a.error}</div>}</div>)}
  </article>
}

function Workers({workers,now}) {
  const f=fleet(workers)
  return <article id="workers"><div className="row"><h2>Worker pool</h2>
    <small>{f.online} online · {f.busy} / {f.slots} online slots busy</small></div>
    {!workers.length ? <p>No workers registered. Start the worker profile to process queued tasks.</p> :
    <div className="scroll"><table><thead><tr><th>Worker</th><th>Heartbeat</th><th>Active leases / slots</th><th>Last seen</th></tr></thead>
    <tbody>{workers.map(w=><tr key={w.id}><td><Id id={w.id}/></td>
      <td><Status value={w.online?'ONLINE':'STALE'}/></td><td>{w.active_leases} / {w.capacity}</td>
      <td title={time(w.last_heartbeat)}>{elapsed(w.last_heartbeat,null,now)} ago</td></tr>)}</tbody></table></div>}
  </article>
}

export function Dashboard({data,page,state,select,filter,move}) {
  const {run,runs,workers,metrics,now}=data
  return <>
    <section className="metrics">{Object.entries({Runs:metrics.total,Running:metrics.running,Succeeded:metrics.succeeded,
      Failed:metrics.failed,'Ready tasks':metrics.ready,Retries:metrics.retries}).map(([label,n])=>
      <div key={label}><small>{label}</small><b>{n.toLocaleString()}</b></div>)}</section>
    <main><article className="list">
      <div className="row"><h2>Run history</h2>
        <select aria-label="Filter by run status" value={state} onChange={e=>filter(e.target.value)}>
          <option value="">All states</option>{['RUNNING','SUCCEEDED','FAILED'].map(s=><option key={s} value={s}>{s.toLowerCase()}</option>)}
        </select></div>
      {!runs.length && <p>No runs on this page.</p>}
      {runs.map(r=><button className="run" key={r.id} aria-pressed={run?.id===r.id} onClick={()=>select(r.id)}>
        <span className="row"><strong>{r.name}</strong><Status value={r.state}/></span>
        <small><Id id={r.id}/> · {time(r.created_at)}</small></button>)}
      <div className="row pager"><button disabled={!page} onClick={()=>move(page-1)}>Previous</button>
      <small>Page {page+1}</small><button disabled={(page+1)*10>=metrics[state.toLowerCase()||'total']} onClick={()=>move(page+1)}>Next</button></div>
    </article><Detail run={run} now={now}/></main>
    <Workers workers={workers} now={now}/>
  </>
}

function App(){
  const [query,set]=useState({page:0,state:'',id:null})
  const [data,show]=useState(null)
  const [error,warn]=useState(false)
  const [paused,pause]=useState(false)
  useEffect(()=>{
    let closed=false,timer
    const control=new AbortController()
    async function poll(){
      try{
        const next=await snapshot(async path=>{
          const r=await fetch('/api'+path,{cache:'no-store',signal:AbortSignal.any([control.signal,AbortSignal.timeout(10000)])})
          if(!r.ok) throw Error(r.status)
          return r.json()
        },query.page,query.state,query.id)
        if(!closed){show(next);warn(false)}
      }catch{if(!closed) warn(true)}
      if(!closed&&!paused) timer=setTimeout(poll,5000)
    }
    poll()
    return ()=>{closed=true;clearTimeout(timer);control.abort()}
  },[query,paused])
  function change(next){show(null);set(next)}
  return <><header><div className="wrap row"><div className="brand"><i>F</i> FlowForge</div><a href="#workers">Worker pool ↓</a></div></header>
    <div className="wrap"><div className="row top"><div><h1>Workflow monitor</h1><small>All-time totals · {data?'Updated '+time(data.now):'Waiting for data'}</small></div>
    <div className="actions"><button onClick={()=>pause(!paused)}>{paused?'Resume':'Pause'} auto-refresh</button>
    <button className="primary" onClick={()=>set({...query})}>↻ Refresh</button></div></div>
    {error && <p role="alert" className="error">Could not refresh. Any displayed data is stale. Check the API connection.</p>}
    {data ? <Dashboard data={data} {...query} select={id=>set({...query,id})}
      filter={state=>change({page:0,state,id:null})} move={page=>change({...query,page,id:null})}/> :
      !error && <p>Loading runs and workers…</p>}</div></>
}

if(typeof document!=='undefined') createRoot(document.getElementById('root')).render(<App/>)
