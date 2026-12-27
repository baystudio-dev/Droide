package com.baystudio.droide.core

/** Caret, selection and text entry for form fields and rich editors. Requires [AgentBrowserDom.runtime]. */
internal object AgentBrowserText {
    val runtime = """
        const T = (() => {
          const plain=e=>e?.tagName==='INPUT'||e?.tagName==='TEXTAREA';
          // An EditContext editor draws its own text and exposes only the part around its caret.
          const drawn=e=>!plain(e)&&!!e?.editContext&&e.isContentEditable!==true;
          const rich=e=>!!e&&!plain(e)&&e.isContentEditable===true||drawn(e);
          const secret=e=>plain(e)&&(e.type==='password'||/password|one-time-code|cc-/.test(D.attr(e,'autocomplete').toLowerCase())||
            !['none','',undefined].includes(getComputedStyle(e).webkitTextSecurity));
          const selection=e=>e.getRootNode().getSelection?.()||document.getSelection();
          function active() {
            let e=document.activeElement;
            while(e?.shadowRoot?.activeElement) e=e.shadowRoot.activeElement;
            return e&&e!==document.body&&e!==document.documentElement?e:null;
          }
          /** Typing must not press a focused button; frames and canvases keep their own focus. */
          const accepts=e=>!!e&&!e.matches('button,summary,a[href],select,video,audio,input:is([type=button],[type=submit],[type=reset],[type=image],'+
            '[type=checkbox],[type=radio],[type=file],[type=range],[type=color]),[role=button],[role=link],[role=checkbox],[role=radio],[role=switch],[role=tab],[role=menuitem],[role=option]');
          function host(e) {while(e.parentElement?.isContentEditable) e=e.parentElement;return e;}
          /** Spaces that only lay out the source between blocks take no room on the page. */
          function shown(n) {const r=document.createRange();r.selectNodeContents(n);return r.getClientRects().length>0;}
          /** Rendered text of an editor with the position of every text node and line break. */
          function map(root) {
            let text='',gap=false;const nodes=[];
            const flush=()=>{if(gap&&nodes.length) text+='\n';gap=false;};
            (function walk(n) {
              if(n.nodeType===3) {if(n.nodeValue&&(/\S/.test(n.nodeValue)||shown(n))) {flush();nodes.push({n,at:text.length});text+=n.nodeValue;}return;}
              if(n.nodeType!==1||n!==root&&n.getAttribute('contenteditable')==='false') return;
              if(n.tagName==='BR') {
                // A last <br> after text only ends its line; alone or after another one it holds a blank line open.
                if(n.nextSibling||!n.previousSibling||n.previousSibling.nodeName==='BR') {
                  flush();nodes.push({n,at:text.length});if(n.nextSibling) text+='\n';else gap=true;
                }
                return;
              }
              const line=n!==root&&!/^(inline|contents|none)/.test(getComputedStyle(n).display);
              gap=gap||line;
              for(let c=n.firstChild;c;c=c.nextSibling) walk(c);
              gap=gap||line;
            })(root);
            return {text:text.replace(/\u00a0/g,' '),nodes};
          }
          function spot(m,root,offset,end) {
            const edge=x=>x.at+(x.n.length||0);
            let i=m.nodes.findIndex(x=>offset<edge(x)||offset===edge(x)&&(end||x.n.nodeType===1));
            if(i>0&&m.nodes[i].at>offset) i--;
            const hit=m.nodes[i<0?m.nodes.length-1:i];
            if(hit?.n.nodeType===1) return [hit.n.parentNode,[...hit.n.parentNode.childNodes].indexOf(hit.n)];
            if(hit) return [hit.n,Math.min(hit.n.length,Math.max(0,offset-hit.at))];
            let e=root;while(e.lastElementChild&&e.lastElementChild.tagName!=='BR') e=e.lastElementChild;
            return [e,0];
          }
          function offset(m,node,at) {
            const own=m.nodes.find(x=>x.n===node);if(own) return own.at+at;
            const r=document.createRange();r.setStart(node,at);
            const next=m.nodes.find(x=>r.comparePoint(x.n,0)>=0);return next?next.at:m.text.length;
          }
          /** Current text and selection; form fields that hide their caret report a null start. [known] is a map of unchanged content. */
          function read(e,known) {
            if(plain(e)) {
              let start=null,end=null;try {start=e.selectionStart;end=e.selectionEnd;} catch(_) {}
              return {text:e.value,start,end};
            }
            if(drawn(e)) {
              const c=e.editContext;return {text:c.text,start:Math.min(c.selectionStart,c.selectionEnd),end:Math.max(c.selectionStart,c.selectionEnd)};
            }
            const m=known||map(e),c=e.editContext;
            if(c&&c.text===m.text) return {text:m.text,start:Math.min(c.selectionStart,c.selectionEnd),end:Math.max(c.selectionStart,c.selectionEnd),m};
            const s=selection(e),r=s?.rangeCount?s.getRangeAt(0):null;
            if(!r||!e.contains(r.startContainer)||!e.contains(r.endContainer)) return {text:m.text,start:null,end:null,m};
            return {text:m.text,start:offset(m,r.startContainer,r.startOffset),end:offset(m,r.endContainer,r.endOffset),m};
          }
          /** Resolve where an edit applies: exact text, an edge, the caret or the whole field. */
          function range(e,at,find) {
            const now=read(e),size=now.text.length,move=(start,end,edge)=>({...now,start,end,edge,moved:true});
            if(drawn(e)) return find||at==='start'||at==='end'?{code:'caret_unavailable',
              message:'This editor places its own caret. Click the text or use arrow keys, Home or End, then type with at=caret.'}:{...now,all:at==='all'};
            if(find) {
              find=find.replace(/\u00a0/g,' ');
              const i=now.text.indexOf(find);
              if(i<0) return {code:'text_not_found',message:'The field does not contain that exact text. Compare it with field.'};
              if(now.text.indexOf(find,i+1)>=0) return {code:'ambiguous_text',message:'That text occurs more than once. Include more of the surrounding text.'};
              return move(i,i+find.length);
            }
            if(at==='all') return move(0,size,'all');
            if(at==='start') return move(0,0,'start');
            return at==='end'||now.start===null?move(size,size,'end'):now;
          }
          function select(e,r) {
            if(plain(e)) {try {e.setSelectionRange(r.start,r.end);return true;} catch(_) {return false;}}
            if(drawn(e)) return true;
            let from=spot(r.m,e,r.start,r.start===r.end),to=spot(r.m,e,r.end,true);
            const s=selection(e);
            // Mentions and images have no text to count. The browser knows where the field really starts and ends.
            if(r.edge&&host(e)===e&&active()===e&&document.execCommand('selectAll')&&s.rangeCount) {
              const all=s.getRangeAt(0),own=document.createRange();own.setStart(...from);own.setEnd(...to);
              if(e.contains(all.commonAncestorContainer)) {
                if(all.compareBoundaryPoints(Range.START_TO_START,own)<0) from=[all.startContainer,all.startOffset];
                if(all.compareBoundaryPoints(Range.END_TO_END,own)>0) to=[all.endContainer,all.endOffset];
              }
              if(r.edge==='start') to=from;else if(r.edge==='end') from=to;
            }
            s.setBaseAndExtent(...from,...to);return true;
          }
          /** Editors that own their document act on beforeinput or paste; the browser edits everything else. */
          function insert(e,text) {
            const context=e.editContext;
            if(context) {
              const from=Math.min(context.selectionStart,context.selectionEnd),to=Math.max(context.selectionStart,context.selectionEnd),caret=from+text.length;
              if(!text&&from===to) return true;
              context.updateText(from,to,text);context.updateSelection(caret,caret);
              return context.dispatchEvent(new TextUpdateEvent('textupdate',{text,updateRangeStart:from,updateRangeEnd:to,selectionStart:caret,selectionEnd:caret}));
            }
            const s=selection(e),r=s?.rangeCount?s.getRangeAt(0):null;
            if(!text&&(!r||r.collapsed)) return true;
            if(!text||text.includes('\n')) {
              const clip=new DataTransfer();if(text) clip.setData('text/plain',text);
              if(!e.dispatchEvent(new ClipboardEvent(text?'paste':'cut',{bubbles:true,cancelable:true,composed:true,clipboardData:clip}))) return true;
            }
            // Removing a selection is a cut to most editors; some only know the Backspace form.
            for(const inputType of text?['insertText']:['deleteByCut','deleteContentBackward']) {
              const before=new InputEvent('beforeinput',{bubbles:true,cancelable:true,composed:true,data:text||null,
                inputType,targetRanges:r?[new StaticRange(r)]:[]});
              if(!e.dispatchEvent(before)) return true;
            }
            if(!text) return document.execCommand('delete');
            // Older editors take typed text from this event. Some engines also insert it here.
            let entered=false;const seen=()=>{entered=true;};
            e.addEventListener('input',seen,true);
            try {
              const typed=document.createEvent('TextEvent');typed.initTextEvent('textInput',true,true,window,text);
              if(!e.dispatchEvent(typed)||entered) return true;
            } catch(_) {} finally {e.removeEventListener('input',seen,true);}
            return document.execCommand('insertText',false,text);
          }
          /** The text next to the caret, so an edit can be checked without a screenshot. */
          function field(e,known) {
            if(!plain(e)&&!rich(e)||['checkbox','radio','file','button','submit','reset','image','hidden'].includes(e.type)) return null;
            if(secret(e)) return {private:true};
            const now=known||read(e);
            const start=now.start??now.text.length,end=now.end??start;
            return {length:now.text.length,...(now.start===null?{}:{caret:end}),before:now.text.slice(Math.max(0,start-200),start),
              ...(end>start?{selected:now.text.slice(start,Math.min(end,start+200))}:{}),after:now.text.slice(end,end+200)};
          }
          return {plain,rich,drawn,active,accepts,host,read,range,select,insert,field};
        })();
    """.trimIndent()
}
