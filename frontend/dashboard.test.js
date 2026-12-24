import test from 'node:test'
import assert from 'node:assert/strict'
import {buildSync} from 'esbuild'
import {createRequire} from 'node:module'
import React from 'react'
import {renderToStaticMarkup} from 'react-dom/server'
import {snapshot,fleet,taskState,elapsed} from './model.js'

const code=buildSync({entryPoints:['app.jsx'],bundle:true,platform:'node',packages:'external',write:false}).outputFiles[0].text
const mod={}
new Function('module','require',code)(mod,createRequire(import.meta.url))
const view=data=>renderToStaticMarkup(React.createElement(mod.exports.Dashboard,{data,page:0,state:''}))
const start='2026-01-01T00:00:00Z', now=Date.parse(start)+2500
const empty={now,workers:[],runs:[],metrics:{total:0,running:0,succeeded:0,failed:0,retries:0,ready:0}}

test('empty dashboard does not request a run',async()=>{
  const requests=[]
  const data=await snapshot(async p=>{requests.push(p);return p==='/metrics'?empty.metrics:[]},0,'',null)
  assert.equal(requests.length,3)
  assert.match(view(data),/No runs/)
  assert.match(view(data),/No workers/)
})

test('retains selected run, filters and shows recovered attempts safely',async()=>{
  const run={name:'Sales',id:'b',state:'SUCCEEDED',created_at:start,steps:[
    {step_key:'count',id:'x',state:'SUCCEEDED',attempt_count:2,max_attempts:3}],
    attempts:[{step_id:'x',attempt_number:1,started_at:start,outcome:'EXPIRED',error:'<script>bad</script>',worker_id:'former'},
    {step_id:'x',attempt_number:2,started_at:start,outcome:'SUCCEEDED',worker_id:'current'}]}
  const data=await snapshot(async path=>{
    if(path==='/metrics') return {...empty.metrics,succeeded:2,retries:1}
    if(path==='/workers') return []
    if(path==='/runs?page=0&size=10&state=SUCCEEDED') return [{...run,id:'a'},run]
    assert.equal(path,'/runs/b')
    return run
  },0,'SUCCEEDED','b')
  const html=view(data)
  for(const text of ['expired','Retry 1','former','current','&lt;script&gt;','1 of 1']) assert.ok(html.includes(text))
})

test('stale workers excluded from usable capacity',()=>{
  assert.deepEqual(fleet([{online:false,capacity:5,active_leases:1},{online:true,capacity:2,active_leases:1}]),
    {online:1,slots:2,busy:1})
})

test('distinguishes delayed and due retries',()=>{
  const s={state:'READY',attempt_count:1,available_at:start}
  assert.equal(taskState(s,now-3000),'BACKOFF')
  assert.equal(taskState(s,now),'RETRY READY')
  assert.equal(elapsed(start,null,now),'2.5 s')
})

test('propagates API failure instead of displaying empty data',async()=>{
  await assert.rejects(snapshot(async()=>{throw Error('offline')},0,'',null),/offline/)
})
