const labels={cpu:'CPU',memory:'内存',disk:'磁盘',rx:'下载',tx:'上传',read:'读取',write:'写入',qps:'每秒请求',p95:'P95',p99:'P99',p50:'P50',avg:'平均',error_percent:'5xx',connections:'连接使用率',wait:'最长等待',failed:'失败栏目',inflight_now:'并发',api_cpu:'业务 CPU',api_memory:'业务内存'}
const colorFor=el=>getComputedStyle(el).getPropertyValue("--tone").trim()
const instances=[]
export function dispose(){while(instances.length)instances.pop().dispose()}
window.addEventListener('resize',()=>instances.forEach(c=>c.resize()))
export function charts(data,range){
 const metrics={}
 for(const row of data?.series||[]){
    metrics[row.metric.__name__.slice(6)]=row.values.map(([x,v])=>[x*1000,Number.isFinite(+v)?+v:null])
 }
 const css=getComputedStyle(document.body), color=k=>css.getPropertyValue('--'+k).trim()
 document.querySelectorAll('[data-plot]').forEach(el=>{
    const mini=el.classList.contains('spark'), keys=el.dataset.plot.split(','),units=el.dataset.unit
    const palette=[color('green'),'#6091e6','#d89a48','#b28adf']
    if(!keys.some(k=>metrics[k]?.some(p=>p[1]!=null))){
        el.classList.add('empty')
        el.textContent=mini?'':data?'该时段暂无数据':'监控服务暂不可用'
        return
    }
    const chart=echarts.init(el,null,{renderer:'svg'})
    instances.push(chart)
    const isDays=range.endsWith('d')
    const series=keys.map((k,i)=>{
        const tone=mini?(colorFor(el)||color('green')):palette[i]
        const scale=units==='ms'?1000:units==='MB/s'||units==='MB'?1/1048576:1
        return {type:'line',name:labels[k],showSymbol:metrics[k]?.length===1,smooth:0.2,symbolSize:5,
         data:(metrics[k]||[]).map(([t,v])=>[t,v==null?null:+(v*scale).toFixed(3)]),
         lineStyle:{width:mini?1.8:2.3,color:tone},itemStyle:{color:tone},
         areaStyle:{color:new echarts.graphic.LinearGradient(0,0,0,1,[{offset:0,color:tone+'40'},{offset:1,color:tone+'02'}])}}
    })
    chart.setOption({animation:false,backgroundColor:'transparent',textStyle:{fontFamily:'inherit',color:color('muted')},
      legend:{show:!mini,top:0,right:4,itemWidth:12,itemHeight:7,icon:'roundRect',textStyle:{color:color('muted')}},
      tooltip:{show:!mini,trigger:'axis',confine:true,valueFormatter:v=>v==null?'暂无数据':v+' '+units},
      grid:mini?{top:3,left:0,bottom:0,right:0}:{left:9,right:20,bottom:4,top:40,containLabel:true},
      xAxis:{type:'time',show:!mini,splitNumber:4,axisLabel:{color:color('muted'),hideOverlap:true,formatter:isDays?'{MM}/{dd}':'{HH}:{mm}'},axisLine:{show:false},axisTick:{show:false}},
      yAxis:{type:'value',show:!mini,min:mini?'dataMin':0,splitNumber:4,axisLabel:{color:color('muted'),formatter:'{value}'+(units==='%'?'%':'')},splitLine:{lineStyle:{type:'dashed',color:color('line')}}},series})
 })
}
