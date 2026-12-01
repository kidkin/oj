<template>
  <section class="paper-admin">
    <h3>试卷与计时</h3>
    <p v-if="locked" class="muted">已有学生开考。可查看答卷或为指定学生安排重考。</p>
    <el-button v-if="locked && canClearPreview" size="small" type="warning" plain @click="clearPreview">清除我的试答，解锁编辑</el-button>
    <fieldset :disabled="locked || !ready">
      <el-radio-group v-model="personal" :disabled="locked || !ready">
        <el-radio :label="false">统一截止时间</el-radio>
        <el-radio :label="true">每人点击开始后独立计时</el-radio>
      </el-radio-group>
      <p v-if="personal">个人时长（分钟）
        <el-input-number v-model="minutes" :min="1" :max="10080" :disabled="locked"/>
        最晚开考时间为比赛结束时间减去个人时长。
      </p>
      <label class="paper-tools">
        比赛类型
        <el-select v-model="mode" :disabled="locked" aria-label="比赛类型">
          <el-option label="常规评测" value="AUTO"/>
          <el-option label="仅编译，赛后人工发起评测" value="DEFERRED"/>
          <el-option label="不评测，仅导出成绩" value="EXPORT_ONLY"/>
        </el-select>
      </label>
      <p v-if="mode==='EXPORT_ONLY'" class="muted">编程题只检查编译。成绩表统计单选题和计分填空题。</p>
      <div class="paper-tools" v-if="!locked">
        <el-button size="small" @click="add('choice')">添加单选题</el-button>
        <el-button size="small" @click="add('blank')">添加填空题</el-button>
        <el-button size="small" @click="add('info')">添加考生资料项</el-button>
        <label class="file-button">导入 JSON <input type="file" accept=".json,application/json" @change="upload"></label>
        <el-button type="text" @click="sample">下载 JSON 模板</el-button>
      </div>
      <details v-for="(item,index) in questions" :key="item.id" :open="item.id===opened" class="paper-item">
        <summary>{{ index+1 }}. {{ types[item.type] }} · {{ item.label || '未填写题干' }}</summary>
        <el-input v-model="item.label" type="textarea" :rows="2" maxlength="4000" placeholder="题干或资料项名称" :disabled="locked"/>
        <div v-if="item.type==='choice'" class="edit-options">
          <p>选中圆点可设为正确答案</p>
          <el-radio-group v-model="item.correct" :disabled="locked">
            <div v-for="(option,k) in item.options" :key="k" class="edit-option">
              <el-radio :label="k">{{ letter(k) }}</el-radio>
              <el-input v-model="item.options[k]" :aria-label="'选项 ' + letter(k)" :disabled="locked"/>
              <el-button v-if="!locked" type="text" :disabled="item.options.length<=2" @click="removeOption(item,k)">删除</el-button>
            </div>
          </el-radio-group>
          <el-button v-if="!locked" size="mini" :disabled="item.options.length>=26" @click="item.options.push('')">添加选项</el-button>
        </div>
        <div v-if="item.type==='blank'" class="edit-options">
          <label>可接受的答案（每行一个）
            <el-input v-model="item.accepted" type="textarea" :rows="2" :disabled="locked"/>
          </label>
        </div>
        <div class="edit-actions">
          <span v-if="item.type!=='info'">分值 <el-input-number v-model="item.points" size="small" :min="0" :max="1000" :disabled="locked"/></span>
          <template v-if="!locked">
            <el-button size="mini" :disabled="index===0" @click="move(index,-1)">上移</el-button>
            <el-button size="mini" :disabled="index===questions.length-1" @click="move(index,1)">下移</el-button>
            <el-button size="mini" type="text" @click="questions.splice(index,1)">删除题项</el-button>
          </template>
        </div>
      </details>
      <el-button v-if="!locked" type="primary" :disabled="!ready || saving" :loading="saving" @click="save">保存试卷与计时</el-button>
    </fieldset>
    <el-button :disabled="!ready" @click="results">查看答卷与成绩</el-button>
    <el-button type="primary" icon="el-icon-download" :disabled="!ready" :loading="exporting" @click="exportResults">导出成绩表</el-button>
    <el-dialog title="答卷与成绩" :visible.sync="show" append-to-body width="min(960px, 96vw)">
      <div v-if="deferred" class="paper-tools">
        <el-button :disabled="working || !gradeRows.length" @click="batch('grade', gradeRows)">评测已交卷学生</el-button>
        <el-button :disabled="working || !publishRows.length" type="primary" @click="batch('publish', publishRows)">公布已完成成绩</el-button>
        <el-button :disabled="working" @click="results">刷新成绩</el-button>
      </div>
      <el-input v-model="search" placeholder="输入账号、姓名或联系方式查询"/>
      <el-table :data="filtered" row-key="uid">
        <el-table-column type="expand">
          <template slot-scope="{row}">
            <p v-for="(value,label) in row.details" :key="label">{{label}}　{{value}}</p>
            <details v-for="attempt in row.history" :key="attempt.id" class="history-attempt">
              <summary>{{ stamp(attempt.resetAt) }} 重考前答卷 · {{ attempt.writtenScore+attempt.programScore }} 分</summary>
              <p v-for="(value,label) in attempt.details" :key="label">{{label}}　{{value}}</p>
            </details>
          </template>
        </el-table-column>
        <el-table-column prop="username" label="账号" min-width="120"/>
        <el-table-column label="状态" min-width="110"><template slot-scope="{row}">{{ status(row) }}</template></el-table-column>
        <el-table-column prop="writtenScore" label="客观题"/>
        <el-table-column v-if="savedMode!=='EXPORT_ONLY'" prop="programScore" label="编程题"/>
        <el-table-column label="总分"><template slot-scope="{row}">{{ row.started ? row.writtenScore+row.programScore : '—' }}</template></el-table-column>
        <el-table-column v-if="deferred" label="评测" min-width="95">
          <template slot-scope="{row}">{{ gradeLabels[row.gradeStatus] || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" :width="deferred ? 206 : 115">
          <template slot-scope="{row}">
            <el-button v-if="deferred && gradeable(row)" :disabled="working" type="text" @click="batch('grade',[row])">评测</el-button>
            <el-button v-if="deferred && row.gradeStatus==='GRADED'" :disabled="working" type="text" @click="batch('publish',[row])">公布</el-button>
            <el-button v-if="row.started" type="text" :disabled="resetting===row.uid" @click="restart(row)">允许重考</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </section>
</template>
<script>
import edu from '@/common/edu-api'

const types = {choice: '单选题', blank: '填空题', info: '考生资料'}
const gradeLabels = {WAITING:'待评测', RUNNING:'评测中', ERROR:'评测失败', GRADED:'待公布', PUBLISHED:'已公布'}
export default {
  props: {cid: {required: true}},
  data() {
    return {types, gradeLabels, mode: 'AUTO', savedMode: 'AUTO', working: false, canClearPreview: false, personal: false, minutes: 120, questions: [], ready: false, locked: false, saving: false, exporting: false,
      opened: '', nextId: 0, show: false, rows: [], search: '', resetting: ''}
  },
  computed: {
    deferred() { return this.savedMode === 'DEFERRED' },
    gradeRows() { return this.rows.filter(this.gradeable) },
    publishRows() { return this.rows.filter(row => row.gradeStatus === 'GRADED') },
    filtered() {
      const key = this.search.trim().toLowerCase()
      return this.rows.filter(row => !key ||
        JSON.stringify([row.username, row.details, (row.history || []).map(attempt => attempt.details)]).toLowerCase().includes(key))
    }
  },
  watch: {
    cid: {immediate: true, async handler(id) {
      this.ready = false
      this.questions = []
      try {
        const settings = await edu.paper(id, '/settings', 'get')
        if (id !== this.cid) return
        this.personal = settings.minutes > 0
        this.minutes = settings.minutes || 120
        this.questions = this.editable(settings.questions)
        this.locked = settings.locked
        this.mode = settings.mode
        this.savedMode = this.mode
        this.canClearPreview = Boolean(settings.canClearPreview)
        this.ready = true
      } catch (e) { /* Request layer displays the server error. */ }
    }}
  },
  methods: {
    letter(index) { return String.fromCharCode(65 + index) },
    editable(items) {
      return items.map(item => ({...item, options: item.options || ['', '', '', ''],
        correct: item.keys && item.type === 'choice' ? item.keys[0].charCodeAt(0) - 65 : null,
        accepted: (item.keys || []).join('\n')}))
    },
    add(type) {
      if (this.questions.length >= 250) return this.$message.warning('最多可添加 250 个题项')
      let id
      do { id = 'question_' + ++this.nextId } while (this.questions.some(item => item.id === id))
      this.questions.push(...this.editable([{id, type, label: '', points: 10}]))
      this.opened = id
    },
    move(index, delta) {
      const item = this.questions.splice(index, 1)[0]
      this.questions.splice(index + delta, 0, item)
      this.opened = item.id
    },
    removeOption(item, index) {
      item.options.splice(index, 1)
      if (item.correct === index) item.correct = null
      else if (item.correct > index) item.correct--
    },
    payload() {
      return this.questions.map(({id, type, label, points, options, correct, accepted}) => {
        if (type === 'info') return {id, type, label}
        if (type === 'choice') return {id, type, label, points, options, keys: correct === null ? [] : [this.letter(correct)]}
        return {id, type, label, points, keys: accepted.split('\n').map(value => value.trim()).filter(Boolean)}
      })
    },
    async upload(event) {
      const file = event.target.files[0]
      if (!file) return
      try {
        if (file.size > 2000000) throw Error()
        const items = JSON.parse((await file.text()).replace(/^\uFEFF/, ''))
        if (!Array.isArray(items) || items.length > 250 || items.some(item => !item || !types[item.type] ||
            (item.keys && (!Array.isArray(item.keys) || item.keys.some(value => typeof value !== 'string'))))) throw Error()
        const questions = this.editable(items)
        if (this.questions.length) await this.$confirm('本次导入会替换当前编辑中的题项。', '导入试卷')
        this.questions = questions
        this.$message.success('已导入到编辑区，保存后生效')
      } catch (error) {
        if (error instanceof Error) this.$message.error('请上传符合模板的 JSON 文件')
      } finally { event.target.value = '' }
    },
    sample() {
      const items = [{id:'q1',type:'choice',label:'1 + 1 等于多少？',options:['1','2','3'],keys:['B'],points:10},
        {id:'q2',type:'blank',label:'2 + 2 等于多少？',keys:['4','四'],points:10}, {id:'school',type:'info',label:'学校'}]
      const url = URL.createObjectURL(new Blob([JSON.stringify(items, null, 2)], {type:'application/json'}))
      const link = document.createElement('a')
      link.href = url
      link.download = '比赛试卷模板.json'
      link.click()
      setTimeout(() => URL.revokeObjectURL(url), 1000)
    },
    async save() {
      const questions = this.payload()
      const missing = questions.find(item => !item.label.trim() ||
        (item.type !== 'info' && (!item.keys.length || !Number.isInteger(item.points))) ||
        (item.type === 'choice' && item.options.some(option => !option.trim())))
      if (missing) {
        this.opened = missing.id
        return this.$message.warning('请补全第 ' + (questions.indexOf(missing) + 1) + ' 项的题干、选项、答案与分值')
      }
      this.saving = true
      try {
        await edu.paper(this.cid, '/settings', 'put', {minutes: this.personal ? this.minutes : 0, questions, mode: this.mode})
        this.savedMode = this.mode
        this.$message.success('试卷已保存')
      } catch (e) { /* Request layer displays the server error. */ }
      finally { this.saving = false }
    },
    async clearPreview() {
      try {
        await this.$confirm('清除你在这场比赛的试答并解锁试卷编辑？','清除试答',{type:'warning'})
        await edu.paper(this.cid,'/clear-preview','post')
        this.locked = false
        this.canClearPreview = false
        this.$message.success('已解锁试卷编辑')
      } catch (e) { /* Cancellation and API errors are handled by the existing controls. */ }
    },
    gradeable(row) {
      return row.started && (row.submitted || Number(row.deadline) <= Date.now()) &&
        (row.gradeStatus === 'WAITING' || row.gradeStatus === 'ERROR')
    },
    async batch(action, rows) {
      const label = action === 'grade' ? '发起评测' : '公布成绩'
      try {
        await this.$confirm(label+'（'+rows.length+' 人）？',label,{type:'warning'})
      } catch (e) { return }
      this.working = true
      try {
        let succeeded = 0
        for (const row of rows) {
          try {
            await edu.paper(this.cid, '/results/'+encodeURIComponent(row.uid)+'/'+action+'?started='+row.started,'post')
            succeeded++
          } catch (e) { /* Keep processing the remaining students. */ }
        }
        await this.results()
        if (succeeded) this.$message.success(label+'成功 '+succeeded+' 人')
      } finally { this.working = false }
    },
    async results() {
      try {
        this.rows = await edu.paper(this.cid, '/results', 'get')
        this.show = true
      } catch (e) { /* Request layer displays the server error. */ }
    },
    async exportResults() {
      const cid = this.cid
      this.exporting = true
      try {
        const {data, headers, status} = await edu.paperExport(cid)
        if (status !== 200 || !String(headers['content-type']).includes('spreadsheetml.sheet')) {
          const error = await data.text().then(JSON.parse).catch(() => ({}))
          this.$message.error(error.msg || '暂时无法下载成绩表')
          return
        }
        const url = URL.createObjectURL(data)
        const link = document.createElement('a')
        link.href = url
        link.download = '比赛成绩-' + cid + '.xlsx'
        document.body.appendChild(link)
        link.click()
        link.remove()
        setTimeout(() => URL.revokeObjectURL(url), 1000)
      } catch (e) {
        this.$message.error('暂时无法下载成绩表')
      } finally { this.exporting = false }
    },
    status(row) {
      if (!row.started) return '等待重考'
      if (row.submitted) return '已交卷'
      return Number(row.deadline) <= Date.now() ? '已到时收卷' : '答题中'
    },
    stamp(value) { return new Date(Number(value)).toLocaleString('zh-CN', {hour12:false}) },
    async restart(row) {
      try {
        await this.$confirm('允许 ' + row.username + ' 重新开考？原答卷会归档，重考从空白试卷开始。', '允许重考', {type:'warning'})
      } catch (e) { return }
      this.resetting = row.uid
      try {
        await edu.paper(this.cid, '/results/' + encodeURIComponent(row.uid) + '/restart?started=' + row.started, 'post')
        await this.results()
        this.$message.success('已允许重考')
      } catch (e) { /* Request layer displays the server error. */ }
      finally { this.resetting = '' }
    }
  }
}
</script>
<style scoped>
.paper-admin{border-top:1px solid #dae4ed;margin-top:24px;padding:18px 0}
.paper-admin fieldset{border:0;margin:0 0 12px;padding:0;min-width:0}
.paper-tools,.edit-actions,.edit-option{display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin:12px 0}
.paper-tools .el-button,.edit-actions .el-button{margin:0}
.paper-item{background:#f8fafc;border:1px solid #dce7ee;border-radius:12px;padding:12px;margin:10px 0}
.paper-item summary,.history-attempt summary{cursor:pointer;margin-bottom:8px}
.edit-option .el-input{width:min(460px,55vw)}
.edit-option .el-radio{margin-right:0}
.file-button{display:flex;align-items:center;gap:6px}
.muted{color:#52677c}
.history-attempt{background:#f5f7fa;margin-top:8px;padding:10px;border-radius:8px}
</style>
