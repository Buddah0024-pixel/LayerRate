/* Slicer-specific OCR parser. Only propose labeled totals or complete filament-table rows. */
(function(root) {
  'use strict';
  const number = '(?:\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:[.,]\\d+)?)';
  function decimal(s) {
    if (s.includes('.') || /^\d{1,3}(,\d{3})+$/.test(s)) return Number(s.replace(/,/g,''));
    return Number(s.replace(',','.'));
  }
  function weights(s) {
    const re = new RegExp('(?:^|[^\\d.,-])(' + number + ')\\s*(kg|g|grams?)\\b','gi');
    return Array.from(s.matchAll(re), m => decimal(m[1]) * (m[2].toLowerCase() === 'kg' ? 1000 : 1)).filter(v=>Number.isFinite(v)&&v>0&&v<=1000000);
  }
  function minutes(s) {
    s=s.trim().replace(/^[:=\-]\s*/,'');
    const re=/^(?:(\d+)\s*(?:days?|d)\s*)?(?:(\d+)\s*(?:hours?|hrs?|h)\s*)?(?:(\d+)\s*(?:minutes?|mins?|m)\s*)?(?:(\d+)\s*(?:seconds?|secs?|s)\s*)?\s*$/i;
    const m=s.match(re);
    if(m && m.slice(1).some(v=>v!==undefined)) {
      const total=Number(m[1]||0)*1440+Number(m[2]||0)*60+Number(m[3]||0)+Number(m[4]||0)/60;
      return total>0 && total<=525600 ? Math.ceil(total) : null;
    }
    // Do not guess whether a two-part colon format means hh:mm or mm:ss.
    const clock=s.match(/^(\d{1,3}):([0-5]\d):([0-5]\d)$/);
    return clock ? Math.ceil(+clock[1]*60 + +clock[2] + +clock[3]/60)||null : null;
  }
  function geometryRows(elements) {
    const rows=[];
    const items=(elements||[]).filter(e=>e.t&&e.b>e.y&&e.r>e.x).sort((a,b)=>(a.y+a.b)-(b.y+b.b));
    for(const e of items) {
      const cy=(e.y+e.b)/2;
      let best=null,dist=Infinity;
      for(const row of rows) {
        const d=Math.abs(row.cy-cy);
        if(d<Math.min(row.h,e.b-e.y)*0.55 && d<dist) {best=row;dist=d;}
      }
      if(!best) {best={cy,h:e.b-e.y,items:[]};rows.push(best);}
      best.items.push(e);
    }
    return rows.sort((a,b)=>a.cy-b.cy).map(row=>row.items.sort((a,b)=>a.x-b.x).map(e=>e.t).join(' '));
  }
  function parse(payload) {
    const clean = x => String(x||'').replace(/[\u00a0\u202f]/g,' ').replace(/\s+/g,' ').trim();
    const raw=String(payload.text||'').split(/\r?\n/).map(clean).filter(Boolean);
    const geometric=geometryRows(payload.elements).map(clean).filter(Boolean);
    const candidates={grams:[],time:[]};
    const add=(type,value,rank)=>{if(value!==null&&value>0)candidates[type].push({value,rank});};
    for(const rows of [raw,geometric]) {
      for(let i=0;i<rows.length;i++) {
        const line=rows[i];
        // Prefer total time over model/prepare time. Never use progress or time remaining.
        const timeLabel=/(?:^|\s)((?:total\s+(?:print(?:ing)?\s+)?time)|(?:estimated\s+print(?:ing)?\s+time)|(?:print\s+time))\s*[:=]?\s*(.*)$/i.exec(line);
        if(timeLabel && !/\b(?:model|remaining|elapsed|prepare|timelapse)\b/i.test(line.slice(0,timeLabel.index))) {
          const tail=timeLabel[2]||rows[i+1]||'';
          const value=minutes(tail);
          add('time',value,/^total/i.test(timeLabel[1])?3:2);
        }
        const explicit=/(?:^|\s)(?:total\s+(?:filament(?:\s+(?:used|usage|weight))?|usage|material(?:\s+used)?|weight)|filament\s+used|used\s+filament)\s*[:=]?\s*(.*)$/i.exec(line);
        if(explicit && !/\bmodel\b/i.test(line.slice(0,explicit.index))) {
          const tail=explicit[1]||(/^[\d.,]/.test(rows[i+1]||'')?rows[i+1]:'');
          const values=weights(tail);
          if(values.length===1) add('grams',values[0],/^total/i.test(line.slice(explicit.index).trim())?4:2);
        }
        // Totals in the filament table (not a column header).
        if(/^total\s*[:=]?\s*[\d.,]/i.test(line)) {
          const values=weights(line);
          if(values.length) add('grams',values.at(-1),3);
          else if(rows===geometric && /^\d/.test(rows[i+1]||'')) {
            const next=weights(rows[i+1]);
            if(next.length) add('grams',next.at(-1),3);
          }
        } else if(/^total\s*[:=]$/i.test(line)) {
          let next=rows[i+1]||'';
          if(/^\d/.test(next)) {
            let v=weights(next);
            if(!v.length && /^\d/.test(rows[i+2]||'')) v=weights(rows[i+2]);
            if(v.length) add('grams',v.at(-1),3);
          }
        }
        // Bambu/Orca compact table: last column is Total, one grams row per filament.
        if(/\bfilament\b/i.test(line)&&/\bmodel\b/i.test(line)&&/\btotal\b/i.test(line)) {
          const header=line.slice(line.search(/\bfilament\b/i));
          const count=(header.match(/\b(?:model|support|flushed|flush|tower|total)\b/gi)||[]).length;
          let sum=0, found=0, unsafe=false;
          for(let k=i+1;k<rows.length;k++) {
            const row=rows[k];
            if(/^(?:filament change|cost|time estimation|prepare|total time|model printing|options|total\b)/i.test(row)) break;
            if(!/^[\d.,]/.test(row)) {unsafe=true;break;}
            const v=weights(row);
            if(v.length===count) {sum+=v.at(-1);found++;}
            else if(v.length) {unsafe=true;break;}
            else if(!/\d\s*m\b/i.test(row)) {unsafe=true;break;}
          }
          if(found&&!unsafe) add('grams',Math.round(sum*1000)/1000,1);
        }
      }
    }
    function best(type) {
      const all=candidates[type]; if(!all.length)return null;
      const top=all.filter(v=>v.rank===Math.max(...all.map(c=>c.rank)));
      const first=top[0].value;
      return top.every(v=>Math.abs(v.value-first)<0.02)?first:null;
    }
    return {grams:best('grams'),minutes:best('time')};
  }
  const api={parse,minutes,geometryRows};
  if(typeof module!=='undefined'&&module.exports) module.exports=api;
  else root.LayerRateScan=api;
})(typeof window!=='undefined'?window:globalThis);
