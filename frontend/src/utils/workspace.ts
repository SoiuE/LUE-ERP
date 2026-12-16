type RouteEntry = {path:string; meta:{permission?:unknown; permissions?:unknown}}
export function landingPage(grants:string[], routes:RouteEntry[]) {
  if(grants.includes('menu.dashboard')) return '/'
  if(grants.includes('menu.mobile')) return '/mobile'
  return routes.find(({path,meta})=>path.startsWith('/') && !path.includes(':') &&
    typeof meta.permission==='string' && grants.includes(meta.permission) &&
    (!Array.isArray(meta.permissions) || meta.permissions.every(p=>grants.includes(p))))?.path
}

export const tasks = [
  {key:'confirm',label:'待确认采购单',source:'purchases',action:'warehouse.goods.purchase'},
  {key:'receive',label:'待收货采购单',source:'purchases',action:'warehouse.goods.receive'},
  {key:'putaway',label:'待上架库存行',source:'stock',action:'warehouse.goods.putaway'},
  {key:'READY_TO_PICK',label:'待拣货履约单',source:'documents',action:'button.fulfillment.operate'},
  {key:'SHORTAGE',label:'缺货履约单',source:'documents',action:'button.fulfillment.operate'},
  {key:'SKU_UNMATCHED',label:'SKU 未匹配',source:'documents',action:'button.fulfillment.operate'},
] as const

export function allowedTasks(grants:string[]) {
  if(!grants.includes('menu.dashboard')) return []
  return tasks.filter(t=>grants.includes(t.action) &&
    grants.includes(t.source==='documents'?'menu.fulfillment':'menu.purchases'))
}

type WorkRow = {status?:string; pendingPutawayQty?:number|string}
export function matchesTask(key:string,row:WorkRow) {
  switch(key) {
    case 'confirm': return row.status==='DRAFT'
    case 'receive': return row.status==='CONFIRMED'||row.status==='PARTIALLY_RECEIVED'
    case 'putaway': return Number(row.pendingPutawayQty)>0
    default: return false
  }
}

export async function workCounts(grants:string[], read:(path:string)=>Promise<{items:WorkRow[];total?:number}>) {
  const counts:Record<string,number|null>={}
  const requests=new Map<string,ReturnType<typeof read>>()
  await Promise.all(allowedTasks(grants).map(async t=>{
    const docs=t.source==='documents'
    const path=docs ? '/api/fulfillment/documents?page=1&pageSize=1&status='+t.key : '/api/goods-procurement/'+t.source
    try {
      if(!requests.has(path)) requests.set(path,read(path))
      const result=await requests.get(path)!
      counts[t.key]=docs ? result.total ?? null : result.items.filter(row=>matchesTask(t.key,row)).length
    } catch { counts[t.key]=null }
  }))
  return counts
}
