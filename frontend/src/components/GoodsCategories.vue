<template>
  <el-button @click="open=true">品类管理</el-button>
  <el-dialog v-model="open" title="货品品类" width="min(680px, 95vw)" append-to-body>
    <p>同一品类共用一套流水号。停用仅停止新发号，历史编码保持不变。</p>
    <el-form @submit.prevent="save" inline>
      <el-form-item label="代码"><el-input v-model="code" :disabled="!!editing" maxlength="16" placeholder="如 TZ" style="width:115px"/></el-form-item>
      <el-form-item label="名称"><el-input v-model="name" maxlength="80" placeholder="如 贴纸" style="width:150px"/></el-form-item>
      <el-button native-type="submit" type="primary" :loading="busy">{{editing?'保存':'添加品类'}}</el-button>
      <el-button v-if="editing" @click="reset">取消</el-button>
    </el-form>
    <el-table :data="items" max-height="400">
      <el-table-column label="代码" prop="code" min-width="90"/>
      <el-table-column label="品类名称" prop="name" min-width="120"/>
      <el-table-column label="已发号" prop="issued" width="82"/>
      <el-table-column label="状态" width="80"><template #default="{row}">{{row.enabled?'启用':'停用'}}</template></el-table-column>
      <el-table-column label="管理" width="148"><template #default="{row}">
        <el-button link type="primary" :disabled="busy" @click="edit(row)">改名</el-button>
        <el-button link :disabled="busy||!!editing" @click="submit(row.id,row.code,row.name,!row.enabled)">{{row.enabled?'停用':'启用'}}</el-button>
      </template></el-table-column>
    </el-table>
  </el-dialog>
</template>
<script setup lang="ts">
import {ref} from 'vue'
import {ElMessage} from 'element-plus'
import {api} from '../api'
type Category={id:number;code:string;name:string;enabled:boolean|number;issued:number}
defineProps<{items:Category[]}>()
const emit=defineEmits<{changed:[]}>()
const open=ref(false),busy=ref(false),name=ref(''),code=ref(''),editing=ref<Category>()
function edit(row:Category){editing.value=row;name.value=row.name;code.value=row.code}
function reset(){editing.value=undefined;code.value='';name.value=''}
function save(){
  const prefix=code.value.trim().toUpperCase()
  if(!/^[A-Z][A-Z0-9]{0,15}$/.test(prefix)||!name.value.trim()) return ElMessage.warning('请填写品类名称和字母开头的英文数字代码')
  void submit(editing.value?.id,prefix,name.value.trim(),editing.value?!!editing.value.enabled:true)
}
async function submit(id:number|undefined,code:string,name:string,enabled:boolean){
  if(busy.value)return
  busy.value=true
  try{
    await api('/api/warehouse-goods/categories',{method:'POST',body:JSON.stringify({id,code,name,enabled})})
    reset()
    emit('changed')
    ElMessage.success('品类已保存')
  }catch(e){ElMessage.error(e instanceof Error?e.message:'品类保存失败')}
  finally{busy.value=false}
}
</script>
