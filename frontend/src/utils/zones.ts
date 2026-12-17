export const zones:Record<string,string>={
  RC:'日常存放区',BH:'备货区',DS:'待上架区',PT:'平台退回区',
  CC:'采购残次区',TG:'待退供应商区',TT:'淘汰品区',BC:'包材存放区'
}
export function zoneUsage(code:string){
  switch(code){
    case 'RC': return '同名主拣位'
    case 'BH': return '备货位'
    case 'DS': return '待上架，禁止拣货'
    case 'BC': return '包材专用'
    default: return zones[code]?'异常隔离，禁止拣货':'旧区域待核查，请选择标准区域'
  }
}
