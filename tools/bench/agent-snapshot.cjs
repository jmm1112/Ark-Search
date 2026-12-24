// Run from the project root with node tools/bench/agent-snapshot.cjs.
// Exercises the shipped helper in a synthetic DOM. Counts traversals, not frame time.
const {readFileSync} = require('node:fs')
const path = 'app/src/main/assets/ark/content.js'
const measure = (source) => {
  const start = source.indexOf('  const deepActiveElement =')
  const end = source.indexOf('  // ---------------------------------------------------------------- messages from the app', start)
  if (start < 0 || end < 0) throw Error("missing helper")
  let scans=0, clicks=0, last
  const shadow = {querySelectorAll:()=>[]}
  const all = Array.from({length:5000},(_,i)=>({shadowRoot:i%1000===0 ? shadow : null}))
  const el={tagName:"A",nodeType:1,href:"https://music.youtube.com/watch?v=test",innerText:"Saiyaara",isConnected:true,
    getAttribute:()=>null,closest:()=>null,getBoundingClientRect:()=>({height:25,width:300,top:10,left:0,right:300,bottom:35}),
    click:()=>clicks++,focus:()=>{},dispatchEvent:()=>{},scrollIntoView:()=>{}}
  const doc={body:{innerText:'Song results'},documentElement:{scrollHeight:1000},activeElement:null,querySelectorAll(q){
    if(q==='*'){scans++;return all}
    return q.includes('a[href]') ? [el] : []
  }}
  const factory=new Function('document','window','port','location','getComputedStyle','flashAgentTarget',
    'const agentNodes=new Map();\n'+source.slice(start,end)+'\nreturn [collectDomSnapshot,executeDomAction]')
  const [snap,act]=factory(doc,{innerHeight:600,innerWidth:360},{postMessage:v=>last=v},{href:'https://music.youtube.com/search?q=Saiyaara'},()=>({}),()=>{})
  for(let i=0;i<100;i++)snap({reqId:'snapshot'})
  const mediaLink=last.elements[0]?.mediaLink
  const action={action:'click',targetId:1,snapshotId:'snapshot'}
  act(action)
  if(clicks!==1) throw Error('normal action failed')
  el.href='https://other.example/'
  act(action)
  return {scans, mediaLink, clicks,staleRejected:!last.ok}
}

const after=measure(readFileSync(path,'utf8'))
console.log(after)
if(after.scans!==100 || after.clicks!==1 || !after.staleRejected || !after.mediaLink) process.exit(1)

// Exercise the same message handler as the add-on, including editor and verification gates.
const source = readFileSync(path,'utf8')
const handler = source.split('} else if (m.type === "agentRead") {')[1].split('} else if (m.type === "extract")')[0]
const helpers = source.slice(source.indexOf('  const deepActiveElement ='),
  source.indexOf('  // ---------------------------------------------------------------- messages from the app'))
const read = new Function('document','port','location','getComputedStyle','pickRoot','m', helpers + '\n' + handler)
const sensitive = ['password', 'one-time-code', 'recaptcha', 'textarea', 'contenteditable', 'cc-']
for (const field of ['', ...sensitive]) {
  const visible = {nodeType:1, getBoundingClientRect:()=>({height:24,width:120})}
  const doc = {body:{innerText:'Selected text'}, querySelectorAll:q=>field && q.includes(field) ? [visible] : []}
  let response
  read(doc,{postMessage:v=>response=v},{href:'https://example.org/'},()=>({}),()=>doc.body,{reqId:'selected'})
  if (response.reqId!=='selected' || (field ? response.safe || response.text : !response.safe || response.text!=='Selected text')) {
    throw Error('Unexpected result for selected tab with field ' + field)
  }
}
console.log('Read-only tab checks passed for a normal page and six protected controls')
