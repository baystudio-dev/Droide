package com.baystudio.droide.core

import kotlinx.serialization.json.*

/** DOM form editing and preparation. Pointer/key events are dispatched by Android. */
internal object AgentBrowserInteraction {
    val operations = setOf("click", "type", "check", "key", "hover", "swipe", "drag", "double_click", "hold", "scroll", "wait_for")
    private val followUps = setOf("check_state", "verify_point", "swipe_position", "type_insert", "type_result", "field_state")

    private val textOperations = setOf("type", "key", "type_insert", "type_result", "field_state")

    fun script(operation: String, target: String, text: String?, submit: Boolean,
        checked: Boolean? = null, optionIndex: Int? = null, at: String? = null, select: String? = null,
        x: Float? = null, y: Float? = null, deltaX: Float? = null, deltaY: Float? = null): String {
        require(operation in operations + followUps) { "Unsupported browser interaction" }
        val args = buildJsonObject {
            put("operation", operation); put("target", target); put("text", text ?: ""); put("submit", submit)
            checked?.let { put("checked", it) }; optionIndex?.let { put("optionIndex", it) }
            at?.let { put("at", it) }; select?.let { put("select", it) }
            x?.let { put("x", it) }; y?.let { put("y", it) }; deltaX?.let { put("dx", it) }; deltaY?.let { put("dy", it) }
        }
        return """
            (() => { try {
              ${AgentBrowserDom.runtime}
              ${if (operation in textOperations) AgentBrowserText.runtime else ""}
              const a=$args, fail=(code,message,retryable=false)=>JSON.stringify({ok:false,code,message,retryable});
              const failedGeometry=g=>JSON.stringify({ok:false,code:g.error,message:g.message,retryable:g.retryable,
                ...(g.interceptor?{blocked_by:D.blocker(g.interceptor,el)}:{})});
              const v=window.visualViewport, vw=v?.width||innerWidth, vh=v?.height||innerHeight;
              const pointed=typeof a.x==='number'&&typeof a.y==='number', stepped=typeof a.dx==='number'||typeof a.dy==='number';
              if(pointed&&!(a.x>=0&&a.y>=0&&a.x<vw&&a.y<vh)) return fail('outside_viewport','The point is outside the '+Math.round(vw)+' by '+Math.round(vh)+' CSS pixel viewport.');
              if(a.operation==='type_insert'||a.operation==='type_result') {
                const edit=D.edit, clean=s=>s.replace(/[\s\u200b\ufeff]+/g,'');
                if(!edit?.el.isConnected||a.operation==='type_insert'&&T.active()!==edit.el)
                  return JSON.stringify({ok:false,code:'target_changed',dispatched:a.operation==='type_result',
                    message:a.operation==='type_result'?'Text was entered and the page replaced the editor. Read the page before typing again.':
                      'The editor was replaced or lost focus. Read the page again.'});
                if(a.operation==='type_insert') return JSON.stringify({ok:true,inserted:T.insert(edit.el,a.text)});
                let seen=T.read(edit.el);
                const now=seen.text, wanted=edit.text.slice(0,edit.start)+a.text.replace(/\u00a0/g,' ')+edit.text.slice(edit.end);
                // Continue after the new text even when the editor redrew itself and lost its caret.
                const caret=edit.start+a.text.length;
                if(seen.m&&seen.start!==caret&&now.startsWith(edit.text.slice(0,edit.start)+a.text)) {
                  T.select(edit.el,{...seen,start:caret,end:caret});seen=T.read(edit.el,seen.m);
                }
                if(now===edit.text&&wanted!==now) return JSON.stringify({ok:false,dispatched:true,code:'text_not_accepted',
                  message:'The editor kept its previous text. Click inside it, then type without a target.',field:T.field(edit.el,seen)});
                return JSON.stringify({ok:true,action:'type',target:D.ref(edit.el),method:'editor',accepted:true,exact:clean(now)===clean(wanted)&&!edit.kept?.some(n=>edit.el.contains(n)&&(n.tagName==='IMG'||n.textContent.trim())),
                  field:T.field(edit.el,seen),submitRequested:a.submit});
              }
              if(a.operation==='field_state') {
                // Slate on Android keeps a forward delete to itself until the next selection event.
                if(/delete$/i.test(a.text)&&D.edit?.el.isConnected&&T.rich(D.edit.el)) document.dispatchEvent(new Event('selectionchange'));
                const edit=D.edit, focused=T.active(), now=edit?.el.isConnected?T.read(edit.el):null;
                const field=focused&&T.field(focused,focused===edit?.el?now:null);
                return JSON.stringify({ok:true,...(field?{field}:{}),...(edit?{focus_moved:focused!==edit.el,
                  changed:!now||now.text!==edit.text||now.start!==edit.start||now.end!==edit.end}:{})});
              }
              const typing=['type','key'].includes(a.operation), loose=typing&&!a.target&&!pointed;
              const way=stepped?(Math.abs(a.dy||0)>=Math.abs(a.dx||0)?(a.dy>0?'down':'up'):(a.dx>0?'right':'left')):a.text||'down';
              const front=pointed?D.hit((v?.offsetLeft||0)+a.x,(v?.offsetTop||0)+a.y):null;
              const resolved=pointed&&!a.target?{el:front,message:'Nothing is at that point.'}:
                loose?{el:T.active()||(a.operation==='key'?document.body:null),error:'no_focused_field',message:'No field has focus. Pass target or click a field first.'}:
                ['scroll','swipe'].includes(a.operation)&&!a.target?{el:D.scrollSurface(way)}:D.resolve(a.target);
              if(!resolved.el) return fail(resolved.error||'target_not_found',resolved.message||'No scroll surface',resolved.retryable);
              // Permission was given for the named target, so a point may only narrow it.
              if(pointed&&a.target&&!D.contains(resolved.el,front)) return JSON.stringify({ok:false,code:'point_outside_target',
                message:'x and y are not on this target. Pass the point without a target, or the target without a point.',
                ...(front?{blocked_by:D.blocker(front,resolved.el)}:{})});
              const el=a.operation==='scroll'&&(a.target||pointed)?D.scrollSurface(way,resolved.el):resolved.el, tag=el.tagName, type=String(el.type||'').toLowerCase();
              const state=()=>typeof el.checked==='boolean'?el.checked:(D.attr(el,'aria-checked')==='true');
              const result=extra=>JSON.stringify({ok:true,action:a.operation,target:D.ref(el),...extra});
              if(a.operation==='check_state') return result({checked:state()});
              function swipePosition() {
                const direction=({up:'down',down:'up',left:'right',right:'left'})[a.text]||'down';
                const pane=D.scrollSurface(direction,el);
                return {surface:D.ref(pane),x:pane.scrollLeft,y:pane.scrollTop,item:D.visibleFeedItem(pane)};
              }
              if(a.operation==='swipe_position') return result({position:swipePosition()});
              if(a.operation==='scroll') {
                const direction=way, before={x:el.scrollLeft,y:el.scrollTop};
                const dx=Math.max(40,el.clientWidth*.8),dy=Math.max(40,el.clientHeight*.8);
                if(!stepped&&!['up','down','left','right','top','bottom'].includes(direction)) return fail('invalid_direction','Use up/down/left/right/top/bottom.');
                if(a.target&&resolved.el!==document.scrollingElement) {
                  const g=D.geometry(resolved.el);if(g.error) return failedGeometry(g);
                }
                const x=stepped?before.x+(a.dx||0):direction==='left'?before.x-dx:direction==='right'?before.x+dx:before.x;
                const y=stepped?before.y+(a.dy||0):direction==='up'?before.y-dy:direction==='down'?before.y+dy:direction==='top'?0:direction==='bottom'?el.scrollHeight:before.y;
                el.scrollTo({left:x,top:y,behavior:'instant'});
                const after={x:el.scrollLeft,y:el.scrollTop}, moved=before.x!==after.x||before.y!==after.y;
                if(!moved) {
                  const modal=el.matches('dialog[open],[role="dialog"],[aria-modal="true"],[role="alertdialog"]');
                  return result({before,after,moved,...(modal?{blocked_by:D.blocker(el,null)}:
                    {hint:'Scroll offset did not change. For a gesture-driven feed use swipe.',next_action:{operation:'swipe',
                     text:({down:'up',up:'down',left:'right',right:'left',top:'down',bottom:'up'})[direction],...(a.target?{target:a.target}:{})}})});
                }
                return result({before,after,moved});
              }
              const geometry=loose?{}:pointed?{point:{x:a.x/vw,y:a.y/vh},bounds:{left:0,top:0,right:1,bottom:1},viewport:{width:vw,height:vh},ref:D.ref(el)}:
                D.geometry(el,a.operation!=='verify_point');
              if(geometry.error) return failedGeometry(geometry);
              D.edit=null;
              if(a.operation==='wait_for') return result({ready:true,...geometry});
              if(a.operation==='check') {
                if(!['checkbox','radio'].includes(type)&&!['checkbox','radio','switch'].includes(D.attr(el,'role')))
                  return fail('not_checkable','Use check only on a checkbox, radio button or switch.');
                if(typeof a.checked!=='boolean') return fail('invalid_checked','A checked boolean is required.');
                if((type==='radio'||D.attr(el,'role')==='radio')&&!a.checked) return fail('invalid_checked','Choose another radio option instead.');
                if(state()===a.checked) return result({already:true,checked:state()});
              }
              if(['click','double_click','hold','check','hover','swipe','drag','verify_point'].includes(a.operation)) return result({prepared:true,html_draggable:el.draggable===true,native_range:tag==='INPUT'&&type==='range',...(a.operation==='swipe'?{position:swipePosition()}:{}),...geometry});
              if(type==='file') return fail('use_upload','Use operation=upload with this target and files to choose project files.');
              if(type==='password') return fail('human_input_required',type+' fields require direct human interaction.');
              if(el.readOnly||D.attr(el,'aria-readonly')==='true') return fail('readonly','Target is read-only.');
              const field=typing&&T.rich(el)?T.host(el):el;
              const refused=r=>JSON.stringify({ok:false,code:r.code,message:r.message,field:T.field(field)});
              if(a.operation==='key') {
                const fresh=!loose&&T.active()!==field;
                if(!loose) {
                  field.focus({preventScroll:true});
                  if(field.getRootNode().activeElement!==field) return fail('not_focusable','Target could not receive keyboard focus.');
                }
                if(T.plain(field)||T.rich(field)) {
                  // A field that was not in use starts at its end, where a tap normally leaves the caret.
                  const at=a.at||(fresh?'end':'caret'), r=T.range(field,at,a.select);
                  if(r.code) return refused(r);
                  if((a.select||at!=='caret')&&!T.select(field,r)&&(a.select||a.at)) return refused({code:'caret_unavailable',message:'This field type hides its caret. Use type to replace its value.'});
                  const now=T.read(field,r.m);D.edit={el:field,text:now.text,start:now.start,end:now.end};
                }
                return result({prepared:true,editing:!!D.edit,focused:T.accepts(T.active())});
              }
              const value=a.text;let previous=null;
              const focus=()=>{field.focus({preventScroll:true});return !D.disabled(el)&&!el.readOnly&&D.attr(el,'aria-readonly')!=='true'&&String(el.type||'').toLowerCase()===type;};
              if(tag==='SELECT') {
                let option=Number.isInteger(a.optionIndex)?el.options[a.optionIndex]:null;
                if(!Number.isInteger(a.optionIndex)) {
                  const matches=[],budget={remaining:20000};
                  for(let i=0;i<Math.min(el.options.length,10000);i++) {const o=el.options[i];if(o.value===value||D.text(o,200,budget)===value) matches.push(o);if(matches.length>1) break;}
                  if(budget.remaining<=0||el.options.length>10000) return fail('option_search_limit','Use an option index from read.');
                  if(matches.length>1) return fail('ambiguous_option','Use the unique option index from read.');
                  option=matches[0];
                }
                if(!option) return fail('option_not_found','Use an option index from the current snapshot.');
                if(option.disabled||option.parentElement?.disabled) return fail('option_disabled','The selected option is disabled.');
                if(!focus()) return fail('target_changed','Field became unavailable while focusing.');
                Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype,'value').set.call(el,option.value);
              } else if(tag==='INPUT'||tag==='TEXTAREA') {
                if(tag==='INPUT'&&!['text','search','email','tel','url','number','date','datetime-local','month','week','time','color','range'].includes(type))
                  return fail('not_typable','This input is not a text/value field.');
                const edit=T.range(el,a.at||(loose?'caret':'all'),a.select);
                if(edit.code) return refused(edit);
                const entered=tag==='INPUT'&&['text','search','email','tel','url'].includes(type)?value.replace(/[\r\n]/g,''):value.replace(/\r\n?/g,'\n');
                const next=edit.text.slice(0,edit.start)+entered+edit.text.slice(edit.end);
                if(el.maxLength>=0&&next.length>el.maxLength) return fail('value_too_long','Text exceeds this field maximum length.');
                const setter=Object.getOwnPropertyDescriptor(tag==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype,'value').set;
                const probe=el.cloneNode(false);setter.call(probe,next);
                if(probe.value!==next) return fail('invalid_value','The browser rejects or changes this value for the field type.');
                if(!focus()) return fail('target_changed','Field became unavailable while focusing.');
                setter.call(el,next);T.select(el,{start:edit.start+entered.length,end:edit.start+entered.length});
                previous=edit.text;
              } else if(T.rich(el)) {
                if(!focus()||T.active()!==field) return fail('target_changed','Field became unavailable while focusing.');
                const edit=T.range(el,a.at||(loose?'caret':'all'),a.select);
                if(edit.code) return refused(edit);
                if(edit.all) return refused({code:'caret_unavailable',message:'Press Ctrl+A in this editor, then type with at=caret to replace everything.'});
                if(edit.moved) T.select(el,edit);
                // The editor learns its new selection from the page before the text is entered.
                const now=T.read(field,el===field?edit.m:null);D.edit={el:field,text:now.text,start:now.start??now.text.length,end:now.end??now.text.length,
                  kept:edit.edge==='all'?[...el.querySelectorAll('img,[contenteditable="false"]')]:[]};
                return result({staged:true});
              } else return fail('not_typable','Target is not editable.');
              const accepted=el.value;
              el.dispatchEvent(new InputEvent('input',{bubbles:true,composed:true,...(value||!a.select?{inputType:'insertText',data:value}:{inputType:'deleteContentBackward'})}));
              el.dispatchEvent(new Event('change',{bubbles:true,composed:true}));
              const exact=el.value===accepted;
              if(!exact&&(tag==='SELECT'||el.value===previous||!el.value))
                return fail('value_not_retained','The page changed the entered value. Inspect it before retrying.');
              return result({method:'dom-fill',accepted:true,exact,length:el.value.length,
                valid:el.validity?el.validity.valid:null,...(tag==='SELECT'?{}:{field:T.field(el)}),submitRequested:a.submit});
            } catch(_) {return JSON.stringify({ok:false,code:'script_failure',message:'Browser action preparation failed. Inspect the current page.'});} })()
        """.trimIndent()
    }

    /** Missing acknowledgments never become successful actions merely because a page read succeeds. */
    fun result(raw: String): JsonObject {
        val result = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: error("Browser action returned no valid acknowledgment")
        require(result["ok"] is JsonPrimitive && result["ok"]?.jsonPrimitive?.isString == false && result["ok"]?.jsonPrimitive?.booleanOrNull != null) {
            "Browser action acknowledgment has no boolean status"
        }
        return result
    }

    fun doubleTapWatch(id: String, target: String, start: Boolean): String = """
        (() => { try { ${AgentBrowserDom.runtime}
          const id=${JsonPrimitive(id)}, el=D.resolve(${JsonPrimitive(target)}).el;
          if (!el) return JSON.stringify({ok:false,code:'target_changed'});
          if ($start) {
            const watch={clicks:0,doubled:false};
            const listener=e=>{if(D.contains(el,e.composedPath()[0])) {if(e.type==='dblclick') watch.doubled=true;else {watch.clicks++;watch.clientX=e.clientX;watch.clientY=e.clientY;}}};
            const clear=()=>{window.removeEventListener('click',listener,true);window.removeEventListener('dblclick',listener,true);
              if(D.doubleTap===watch) delete D.doubleTap;clearTimeout(watch.timer);};
            D.doubleTap?.clear();Object.assign(watch,{id,clear});D.doubleTap=watch;
            window.addEventListener('click',listener,true);window.addEventListener('dblclick',listener,true);watch.timer=setTimeout(clear,2500);
            return JSON.stringify({ok:true});
          }
          const w=D.doubleTap;if(!w||w.id!==id) return JSON.stringify({ok:false,code:'double_click_unconfirmed',dispatched:true});
          w.clear();
          if(!w.doubled&&w.clicks===2&&el.isConnected&&!D.disabled(el)) {
            const g=D.geometry(el,false);if(!g.point) return JSON.stringify({ok:false,code:'target_changed',dispatched:true});
            el.dispatchEvent(new MouseEvent('dblclick',{detail:2,bubbles:true,cancelable:true,composed:true,view:window,clientX:w.clientX,clientY:w.clientY}));
            w.doubled=true;
          }
          return JSON.stringify({ok:w.doubled,action:'double_click',dispatched:true,clicks:w.clicks,dblclick:w.doubled});
        } catch(_) {return JSON.stringify({ok:false,code:'double_click_unconfirmed'});} })()
    """.trimIndent()

    fun verifyPoint(target: String, x: Float, y: Float): String {
        require(x.isFinite() && y.isFinite() && x in 0f..1f && y in 0f..1f)
        return """
            (() => { try { ${AgentBrowserDom.runtime}
              const r=D.resolve(${JsonPrimitive(target)}),v=window.visualViewport;
              const hit=D.hit($x*(v?.width||innerWidth)+(v?.offsetLeft||0),$y*(v?.height||innerHeight)+(v?.offsetTop||0));
              if(r.el&&!D.disabled(r.el)&&D.contains(r.el,hit)) return JSON.stringify({ok:true});
              return JSON.stringify({ok:false,code:'target_changed',message:'Target changed before dispatch. Read the page again.',
                ...(r.el&&hit&&!D.contains(r.el,hit)?{blocked_by:D.blocker(hit,r.el)}:{})});
            } catch(_) {return JSON.stringify({ok:false,code:'verification_failed'});} })()
        """.trimIndent()
    }
}
