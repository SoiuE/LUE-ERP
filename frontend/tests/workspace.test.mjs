import {test} from 'node:test'
import assert from 'node:assert/strict'
import {landingPage,allowedTasks,workCounts,matchesTask} from '../src/utils/workspace.ts'

const buyer=['menu.dashboard','menu.purchases','warehouse.goods.purchase']
const all=[...buyer,'warehouse.goods.receive','warehouse.goods.putaway','menu.fulfillment','button.fulfillment.operate']
const routes=[
  {path:'/skus/:id',meta:{permission:'master.skus.view'}},
  {path:'/warehouse-goods',meta:{permission:'master.goods.view'}},
  {path:'/purchases',meta:{permission:'menu.purchases'}}
]
test('管理员、移动端、仅货品、无可用菜单的登录落点',()=>{
  assert.equal(landingPage(all,routes),'/')
  assert.equal(landingPage(['menu.mobile'],routes),'/mobile')
  assert.equal(landingPage(['master.goods.view'],routes),'/warehouse-goods')
  assert.equal(landingPage(['master.skus.view'],routes),undefined)
  assert.equal(landingPage([],routes),undefined)
})
test('工作台、菜单和操作权限缺一时不发待办请求',async()=>{
  let calls=0
  for(const grants of [buyer.slice(1),buyer.slice(0,2),[buyer[0],buyer[2]],['menu.dashboard','menu.fulfillment']]){
    assert.deepEqual(await workCounts(grants,async()=>{calls++;return {items:[]}}),{})
  }
  assert.equal(calls,0)
})
test('兼岗与撤权后重新匹配任务',()=>{
  assert.equal(allowedTasks(all).length,6)
  assert.deepEqual(allowedTasks(buyer).map(t=>t.key),['confirm'])
  assert.deepEqual(allowedTasks([...buyer,'warehouse.goods.receive']).map(t=>t.key),['confirm','receive'])
})
test('采购共用请求，履约采用全量计数，单项失败不置零',async()=>{
  const calls=[]
  const result=await workCounts(all,async path=>{
    calls.push(path)
    if(path.endsWith('purchases')) return {items:['DRAFT','CONFIRMED','PARTIALLY_RECEIVED','RECEIVED'].map(status=>({status}))}
    if(path.endsWith('stock')) return {items:[0,'3.5',-1].map(pendingPutawayQty=>({pendingPutawayQty}))}
    if(path.endsWith('SHORTAGE')) throw Error('offline')
    return {items:[{}],total:320}
  })
  assert.equal(calls.length,5)
  assert.deepEqual(result,{confirm:1,receive:2,putaway:1,READY_TO_PICK:320,SHORTAGE:null,SKU_UNMATCHED:320})
  assert.equal(matchesTask('unknown',{}),false)
})
