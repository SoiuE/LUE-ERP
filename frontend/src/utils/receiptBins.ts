export function receiptBins(bins:any[],line:any,selected:any[],qty:number){
  const code=String(line.receiptCode||line.goodsCode)
  const rank=(b:any)=>b.assignedGoodsId!=null?0:b.zoneCode==='RC'?1:b.zoneCode==='BH'?2:3
  return bins.filter(b=>{
    if(b.room!=null && Number(b.room)<=0)return false
    if(b.locationType==='PENDING_PUTAWAY')return true
    if(b.cardGoodsId!=null && Number(b.cardGoodsId)!==Number(line.goodsId))return false
    if(Number(b.assignmentCount)>0)return Number(b.assignmentCount)===1 && Number(b.assignedGoodsId)===Number(line.goodsId)
    if(Number(b.occupiedRows)||Number(b.openTasks)||selected.some(x=>x.id!==line.id&&x.locationId===b.id))return false
    if(b.zoneCode==='RC')return b.locationCode===code
    if(b.slotCategory && b.cardGoodsId==null){
      const n=Number(code.slice(b.slotCategory.length+1))
      return code.startsWith(b.slotCategory+'-') && n>=b.firstNo && n<=b.lastNo
    }
    return true
  }).map(b=>({...b,tooSmall:b.room!=null&&Number(b.room)<qty}))
    .sort((a,b)=>Number(a.tooSmall)-Number(b.tooSmall)||rank(a)-rank(b))
}

export function receiptHint(b:any){
  const kind=b.locationType==='PENDING_PUTAWAY'?'待上架':b.assignedGoodsId!=null?'本货品已绑定':b.slotCategory?'收货时开箱并绑定':'收货时绑定'
  return kind+(b.room==null?' · 未设上限':' · 可收 '+Number(b.room))+(b.tooSmall?'，请调小本次数量':'')
}
