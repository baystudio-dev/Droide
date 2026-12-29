#!/usr/bin/env python3
"""Production DOM-script regression fixtures in isolated Chromium, not Android WebView certification."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jars', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--chromium', default='/usr/bin/chromium')
    parser.add_argument('--temp-root', type=Path, default=Path('/dev/shm'))
    args = parser.parse_args()
    inputs = [ROOT / f'app/src/main/java/com/baystudio/droide/core/{name}.kt'
              for name in ['AgentBrowserDom', 'AgentBrowserText', 'AgentBrowserInteraction', 'AgentBrowserSnapshot', 'BrowserBlobStream', 'AgentBrowserDrag']]
    inputs.append(ROOT / 'tools/web-verification/BrowserActionProbe.kt')
    cp = os.pathsep.join(str(p.resolve()) for p in sorted(args.jars.glob('*.jar')))
    cases = []
    with tempfile.TemporaryDirectory(prefix='droide-browser-actions-', dir=args.temp_root) as temporary:
        os.environ['TMPDIR'] = temporary
        classes = Path(temporary) / 'classes'
        subprocess.run(['java', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                        '-jvm-target', '17', '-classpath', cp, '-d', str(classes), *map(str, inputs)], check=True)
        bridge = subprocess.Popen(['java', '-cp', str(classes) + os.pathsep + cp, 'com.baystudio.droide.core.BrowserActionProbe'],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        def script(operation, target='', **options):
            bridge.stdin.write(json.dumps(dict(operation=operation, target=target, **options)) + '\n'); bridge.stdin.flush()
            return json.loads(bridge.stdout.readline())
        try:
            with sync_playwright() as playwright:
                browser = playwright.chromium.launch(executable_path=args.chromium, headless=True,
                    args=['--no-sandbox', '--disable-dev-shm-usage'], env={**os.environ, 'TMPDIR': temporary})
                context = browser.new_context(viewport={'width': 640, 'height': 480}, has_touch=True)
                context.route('**/*', lambda route: route.fulfill(status=200, content_type='text/html', body='<!doctype html><body></body>'))
                def page(body):
                    p = context.new_page(); p.goto('https://droide-fixture.test/page')
                    p.set_content('<!doctype html><html><body>' + body + '</body></html>'); return p
                def call(p, operation, target='#target', **options):
                    return json.loads(p.evaluate(script(operation, target, **options)))
                def tap(p, target='#target', **options):
                    result = call(p, 'check' if 'checked' in options else 'click', target, **options)
                    assert result['ok'], result
                    if result.get('already'): return result
                    assert result['prepared'], result
                    point = result['point']; size = p.viewport_size
                    p.touchscreen.tap(point['x'] * size['width'], point['y'] * size['height'])
                    return result
                def reject(name, html, operation, expected, observation, unchanged, **options):
                    p = page(html); result = call(p, operation, **options)
                    assert result['ok'] is False and result['code'] == expected, (name, result)
                    assert p.evaluate(observation) == unchanged, name
                    cases.append(name); p.close()
                rejects = [
                    ('disabled_click', '<button id="target" disabled onclick="window.count++">x</button>', 'click', 'disabled'),
                    ('hidden_click', '<button id="target" style="display:none" onclick="window.count++">x</button>', 'click', 'not_visible'),
                    ('covered_click', '<button id="target" onclick="window.count++">x</button><div style="position:fixed;inset:0;z-index:100">cover</div>', 'click', 'covered'),
                    ('ambiguous_selector', '<button class="target" onclick="window.count++">x</button><button class="target">y</button>', 'click', 'ambiguous_target'),
                    ('readonly_input', '<input id="target" readonly value="old">', 'type', 'readonly'),
                    ('disabled_input', '<input id="target" disabled value="old">', 'type', 'disabled'),
                    ('invalid_number', '<input id="target" type="number" value="7">', 'type', 'invalid_value'),
                    ('submit_not_typable', '<input id="target" type="submit" value="old">', 'type', 'not_typable'),
                    ('button_not_typable', '<button id="target" value="old">Button</button>', 'type', 'not_typable'),
                    ('password_guard', '<input id="target" type="password" value="old">', 'type', 'human_input_required'),
                    ('file_guard', '<input id="target" type="file">', 'type', 'use_upload'),
                    ('maxlength_guard', '<input id="target" maxlength="2" value="old">', 'type', 'value_too_long'),
                ]
                for name, html, operation, code in rejects:
                    is_click = operation == 'click'; old = 0 if is_click else '7' if name == 'invalid_number' else '' if name == 'file_guard' else 'old'
                    reject(name, '<script>window.count=0</script>' + html, operation, code,
                           'window.count' if is_click else 'document.querySelector("#target").value', old,
                           target='.target' if name == 'ambiguous_selector' else '#target', text='invalid-number' if name == 'invalid_number' else 'changed')
                for name, html in [
                    ('tiny_html', '<button id="target" style="width:12px;height:12px;padding:0" onclick="count++">x</button>'),
                    ('tiny_svg', '<svg id="target" role="button" width="12" height="12" onclick="count++"><rect width="12" height="12" fill="blue"/></svg>'),
                    ('pointer_widget', '<div id="target" role="button" style="width:100px;height:40px" onpointerdown="count++">Pointer</div>'),
                    ('trusted_widget', '<button id="target" onclick="if(event.isTrusted)count++">Trusted</button>')]:
                    p = page('<script>window.count=0</script>' + html); tap(p); assert p.evaluate('count') == 1, name
                    cases.append(name); p.close()
                p = page('<div id="host"></div><script>window.count=0;host.attachShadow({mode:"open"}).innerHTML=`<label for="name">Your name</label><input id="name"><button id="target">Shadow</button>`;host.shadowRoot.querySelector("button").onclick=()=>count++</script>')
                snapshot = call(p, 'snapshot'); assert any(e['name'] == 'Your name' for e in snapshot['elements'])
                tap(p); assert p.evaluate('count') == 1; cases.append('shadow_discovery_and_click'); p.close()
                p = page('<button id="target">Original</button>')
                ref = call(p, 'snapshot')['elements'][0]['id']
                p.evaluate('(ref)=>target.outerHTML=`<button data-droide-agent-id="${ref}" id="target">Replacement</button>`', ref)
                result = call(p, 'click', ref); assert result['ok'] is False and result['code'] == 'stale_reference'
                cases.append('copied_attribute_cannot_retarget_reference'); p.close()
                p = page('<button id="target">First document</button>'); old_ref = call(p, 'snapshot')['elements'][0]['id']
                p.goto('https://droide-fixture.test/another'); p.set_content('<button id="target">New document</button>')
                new_ref = call(p, 'snapshot')['elements'][0]['id']; assert old_ref != new_ref
                assert call(p, 'click', old_ref)['code'] == 'stale_reference'
                cases.append('references_do_not_cross_documents'); p.close()
                user = page('<input id="draft"><div style="height:1800px"></div>')
                user.set_viewport_size({'width':390,'height':844})
                user.locator('#draft').fill('Keep this draft'); user.evaluate('scrollTo(0,240)')
                agent = page('<style>@media(max-width:700px){#desk{display:none}}@media(min-width:701px){#phone{display:none}}</style>'
                             '<input id="field"><button id="desk" onclick="window.layout=1">Wide menu</button>'
                             '<button id="phone" onclick="window.layout=2">Compact menu</button>')
                for width, height, button, label, layout in [(1280,800,'desk','Wide menu',1),(390,844,'phone','Compact menu',2),(1024,600,'desk','Wide menu',1)]:
                    agent.set_viewport_size({'width':width,'height':height})
                    observed = call(agent,'snapshot')
                    assert observed['viewport'] == {'width':width,'height':height}
                    assert label in [e['name'] for e in observed['elements']]
                    tap(agent,'#'+button); assert agent.evaluate('window.layout') == layout
                    if width == 1280: assert call(agent,'type','#field',text='Agent draft')['ok']
                    assert agent.locator('#field').input_value() == 'Agent draft'
                    assert user.locator('#draft').input_value() == 'Keep this draft' and user.evaluate('scrollY') == 240
                cases.append('independent_documents_and_responsive_controls_survive_live_resize'); agent.close(); user.close()
                p = page('<button id="target" disabled>Later</button><script>setTimeout(()=>target.disabled=false,200)</script>')
                deadline = time.monotonic() + 2
                while True:
                    result = call(p, 'click')
                    if result['ok']: break
                    assert result.get('retryable') and time.monotonic() < deadline; time.sleep(.07)
                cases.append('delayed_ready_preparation'); p.close()
                p = page('<style>body{margin:0;height:2200px}header{position:fixed;inset:0 0 auto;height:75px;background:white;z-index:2}button{position:absolute;top:780px}</style><header>Menu</header><button id="target" onclick="window.taps++">Continue</button>')
                p.evaluate('window.taps=0;scrollTo(0,760)')
                assert call(p, 'snapshot')['elements'][0]['pointer_state'] == 'covered'
                assert p.evaluate('scrollY') == 760
                tap(p)
                assert p.evaluate('window.taps') == 1
                cases.append('sticky_header_scrolls_to_reachable_target'); p.close()
                p = page('<button id="target" style="position:fixed;left:0;top:0;width:100px;height:40px" onclick="window.taps++">Go</button><div style="position:fixed;left:6px;right:0;top:0;height:40px;background:white" onclick="window.wrong++"></div>')
                p.evaluate('window.taps=0;window.wrong=0')
                tap(p)
                assert p.evaluate('[taps,wrong]') == [1,0]
                cases.append('partially_covered_button_receives_one_native_tap'); p.close()
                p = page('<button id="target" onclick="window.taps++">Save</button>' + '<button>Other</button>'*55 +
                         '<dialog aria-label="Preferences"><input value="PRIVATE-FIELD"><button id="close" onclick="this.parentElement.close()">Close</button></dialog>')
                p.evaluate('window.taps=0;document.querySelector("dialog").showModal()')
                observed = call(p, 'snapshot')
                assert observed['elements'][0]['pointer_state'] == 'covered'
                denial = call(p, 'click')
                assert denial['code'] == 'covered' and p.evaluate('taps') == 0
                layer = denial['blocked_by']
                assert layer['tag'] == 'dialog' and layer['name'] == 'Preferences'
                assert 'PRIVATE-FIELD' not in json.dumps([observed, denial])
                close = next(c['id'] for c in layer['controls'] if c['name'] == 'Close')
                tap(p, close); tap(p)
                assert p.evaluate('taps') == 1
                cases.append('modal_identifies_reachable_controls_beyond_element_page'); p.close()
                p = page('<style>body{height:1900px}#target{position:absolute;top:540px}</style><button id="target" onclick="window.taps++">Save</button>'
                         '<div aria-label="Cookie preferences" style="position:fixed;inset:0;background:white"><button onclick="this.parentElement.remove()">Dismiss</button></div>')
                p.evaluate('window.taps=0;scrollTo(0,500)')
                denial = call(p,'click')
                assert denial['code'] == 'covered' and denial['blocked_by']['name'] == 'Cookie preferences'
                assert p.evaluate('[scrollY,taps]') == [500,0]
                dismiss = next(c['id'] for c in denial['blocked_by']['controls'] if c['name']=='Dismiss')
                tap(p,dismiss); tap(p); assert p.evaluate('taps') == 1
                cases.append('full_screen_fixed_banner_returns_controls_without_scrolling_behind_it'); p.close()
                p = page('<label for="target">Accept</label><input id="target" type="checkbox"><script>window.count=0;target.onchange=()=>count++</script>')
                tap(p, checked=True); assert tap(p, checked=True)['already']
                assert p.evaluate('target.checked && count===1'); assert call(p, 'snapshot')['elements'][0]['checked'] is True
                cases.append('checkbox_idempotent_and_observable'); p.close()
                p = page('<style>html,body{height:100%;overflow:hidden}</style><div id="target" style="width:200px;height:100px;overflow:auto"><div style="width:1500px;height:1500px">Long</div></div>')
                assert call(p, 'scroll', text='down')['moved']; assert call(p, 'scroll', text='right')['moved']
                assert p.evaluate('target.scrollTop>0&&target.scrollLeft>0'); assert call(p, 'snapshot')['elements'][0]['scrollable']
                cases.append('nested_horizontal_vertical_scroll'); p.close()
                p = page('<input id="target"><script>window.injected=false</script>')
                value = '\");window.injected=true;// 🚀'
                assert call(p, 'type', text=value)['ok']; assert p.evaluate('target.value') == value and not p.evaluate('injected')
                assert call(p, 'type', text='')['ok'] and p.evaluate('target.value') == ''
                cases.append('escaped_unicode_and_empty_fill'); p.close()
                p = page('<input id="target" value="old" oninput="this.value=\'old\'">')
                assert call(p, 'type', text='new')['code'] == 'value_not_retained'; cases.append('controlled_field_rejection_reported'); p.close()
                p = page('<label for="target">City</label><select id="target"><option value="secret-a">Jakarta</option><option value="secret-b">Bandung</option></select>')
                snapshot = call(p, 'snapshot'); field = snapshot['elements'][0]
                assert field['name'] == 'City' and field['options'][1]['label'] == 'Bandung' and 'secret-b' not in json.dumps(snapshot)
                assert call(p, 'type', option_index=1)['ok'] and p.evaluate('target.value') == 'secret-b'
                cases.append('select_discovery_and_index'); p.close()
                p = page('<iframe srcdoc="<button>Frame</button>"></iframe>')
                snapshot = call(p, 'snapshot'); assert snapshot['source_incomplete'] and snapshot['frames'][0]['available'] is False
                cases.append('frame_coverage_explicit'); p.close()
                p = page('<form id="form"><label for="name">Name</label><input id="name" name="name" required><label for="email">Email</label><input id="email" name="email" type="email" required><select id="city" name="city"><option value="jkt">Jakarta</option><option value="bdg">Bandung</option></select><textarea id="note" name="note"></textarea><input id="terms" name="terms" type="checkbox" required><input id="regular" type="radio" name="shipping" value="regular" checked><input id="express" type="radio" name="shipping" value="express"><button id="send">Send</button></form><script>window.sent=[];form.onsubmit=e=>{e.preventDefault();sent.push(Object.fromEntries(new FormData(form)))}</script>')
                fields = call(p, 'snapshot')['elements']; name_ref = next(e['id'] for e in fields if e['name'] == 'Name')
                for target, value in [(name_ref, 'Nadia'), ('#email', 'nadia@example.test'), ('#note', 'Delivery note')]:
                    assert call(p, 'type', target, text=value)['ok']
                assert call(p, 'type', '#city', option_index=1)['ok']
                tap(p, '#terms', checked=True); tap(p, '#express', checked=True); tap(p, '#send')
                assert p.evaluate('sent') == [{'name':'Nadia','email':'nadia@example.test','city':'bdg','note':'Delivery note','terms':'on','shipping':'express'}]
                cases.append('form_discovery_fill_and_single_submission'); p.close()
                for size in [{'width':390,'height':844}, {'width':1280,'height':800}]:
                    p = page('<style>*{box-sizing:border-box}html,body{overflow:hidden;margin:0}main{height:100vh;overflow-y:auto;scroll-snap-type:y mandatory}article{height:100vh;scroll-snap-align:start}video{width:80%;height:65%}</style>'
                             '<main>'+'<article><video controls muted playsinline></video></article>'*3+'</main>')
                    p.set_viewport_size(size)
                    snapshot = call(p, 'snapshot')
                    videos = [e for e in snapshot['elements'] if e['tag']=='video']
                    assert len(videos)==3 and videos[0]['media']['paused'] and videos[0]['media']['controls']
                    for offset in (1,2):
                        result = call(p,'scroll','',text='down')
                        assert result['moved'] and result['after']['y']==offset*size['height'] and p.evaluate('scrollY')==0, result
                    assert not call(p,'scroll','',text='down')['moved']
                    assert call(p,'scroll','',text='up')['after']['y']==size['height']
                    cases.append('vertical_video_snap_feed_'+str(size['width']));p.close()
                p = page('<style>body{height:3000px}#scroller{height:100vh;overflow:auto}</style><main id="scroller"><div style="height:3500px"></div></main><dialog>Confirm</dialog>')
                p.evaluate('document.querySelector("dialog").showModal()')
                stopped=call(p,'scroll','',text='down')
                assert not stopped['moved'] and stopped['blocked_by']['tag']=='dialog' and p.evaluate('scroller.scrollTop+scrollY')==0
                cases.append('modal_keeps_background_feed_still');p.close()
                p = page('<style>*{margin:0}html,body{height:100%;overflow:hidden}main{overflow:auto;height:100vh}aside{position:fixed;top:0;bottom:0;left:48%;width:4%;background:white}</style><main><div style="height:300vh">feed</div></main><aside></aside>')
                assert call(p,'scroll','',text='down')['moved'] and p.evaluate('document.querySelector("main").scrollTop>0&&scrollY===0')
                cases.append('reachable_feed_beside_a_narrow_fixed_overlay');p.close()
                p = page('<video id="clip" style="width:240px;height:160px" playsinline muted loop></video><button id="target" onclick="clip.play()">Play</button>')
                p.evaluate("""async () => {
                    const canvas=document.createElement('canvas'); canvas.width=64;canvas.height=48;
                    const g=canvas.getContext('2d'), stream=canvas.captureStream(15);
                    const recorder=new MediaRecorder(stream,{mimeType:'video/webm'}),chunks=[];
                    const done=new Promise(resolve=>{recorder.ondataavailable=e=>chunks.push(e.data);recorder.onstop=resolve});
                    recorder.start();for(let i=0;i<10;i++){g.fillStyle=i%2?'red':'blue';g.fillRect(0,0,64,48);await new Promise(r=>setTimeout(r,65))}
                    recorder.stop();await done;stream.getTracks().forEach(t=>t.stop());
                    clip.src=URL.createObjectURL(new Blob(chunks,{type:'video/webm'}));
                }""")
                tap(p);p.wait_for_function('clip.videoWidth===64&&clip.currentTime>0')
                media=next(e for e in call(p,'snapshot')['elements'] if e['tag']=='video')
                assert media['media']['ready_state']>=2 and not media['media']['paused'] and 'blob:' not in json.dumps(media)
                cases.append('native_tap_playback_and_media_state_without_source_url');p.close()
                p = page('<p>Download</p>')
                address = p.evaluate("""() => {const b=new Uint8Array(110003);for(let i=0;i<b.length;i++)b[i]=i%251;return URL.createObjectURL(new Blob([b]))}""")
                assert p.evaluate(script('blob_stream',address,text='download-fixture')) is True
                ack=p.evaluate("""async () => {
                    const c=new MessageChannel(), result=[];
                    const done=new Promise((resolve,reject)=>{const stop=setTimeout(()=>reject('timeout'),4000);let offset=0;
                      c.port1.onmessage=e=>{if(e.data.startsWith('size:')) {result.push(e.data)}
                        else {const s=atob(e.data);for(let i=0;i<s.length;i++)if(s.charCodeAt(i)!==(offset+i)%251){reject('bytes');return}
                          offset+=s.length;result.push(s.length)}
                        if(offset===110003){clearTimeout(stop);c.port1.postMessage('close');resolve(result)}
                        else c.port1.postMessage('next')};
                    });window.postMessage('download-fixture',location.origin,[c.port2]);return await done}""")
                assert ack==['size:110003',49152,49152,11699], ack
                cases.append('generated_blob_download_verified_across_three_bounded_chunks');p.close()
                p = page('<style>body{margin:0;height:2000px}main{height:160px;overflow:auto}section{height:90px;overflow:auto}</style>'
                         '<main><section><article style="height:500px"><button id="target">Video</button></article></section><div style="height:600px"></div></main>')
                assert call(p, 'scroll', '#target', text='down')['moved']
                assert p.evaluate('document.querySelector("section").scrollTop>0 && document.querySelector("main").scrollTop===0 && scrollY===0')
                p.evaluate('document.querySelector("section").scrollTop=1000')
                assert not call(p, 'scroll', 'section', text='down')['moved']
                assert p.evaluate('document.querySelector("main").scrollTop===0 && scrollY===0')
                cases.append('scroll_from_child_uses_nearest_pane_and_explicit_boundary'); p.close()

                p = page('<style>body{margin:0;overflow:hidden}main{width:100vw;height:100vh;touch-action:none}</style>'
                         '<main></main><script>window.moves=0;document.querySelector("main").ontouchmove=e=>moves++</script>')
                fixed = call(p, 'scroll', '', text='down')
                assert not fixed['moved'] and fixed['next_action']=={'operation':'swipe','text':'up'}
                ready = call(p, 'swipe', '', text='up')
                assert ready['ok'] and call(p,'point',ready['target'],**ready['point'])['ok']
                touch = p.context.new_cdp_session(p)
                for op,y in [('touchStart',360),('touchMove',310),('touchMove',230),('touchMove',130),('touchEnd',0)]:
                    touch.send('Input.dispatchTouchEvent',{'type':op,'touchPoints':[{'x':320,'y':y}] if op!='touchEnd' else []})
                assert p.evaluate('moves')>0
                cases.append('targetless_swipe_on_gesture_driven_feed'); p.close()

                p=page('<style>body{margin:0;overflow:hidden}article,video{width:100vw;height:100vh;display:block}</style>'
                       '<article><video id="clip"></video></article>')
                ready=call(p,'swipe','',text='up');ref=ready['target']
                def position():return call(p,'swipe_position',ref,text='up')['position']
                p.evaluate("clip.src='/first.mp4'")
                first=position()
                p.evaluate("clip.src='/second.mp4'")
                second=position()
                assert first['x']==second['x'] and first['y']==second['y'] and first['item']!=second['item']
                assert position()==second and '.mp4' not in json.dumps(second)
                cases.append('recycled_feed_video_advances_without_scroll_offset_or_url_disclosure');p.close()

                p = page('<button id="target" style="position:absolute;left:20px;top:40px;width:6px;height:6px;padding:0;border:0"></button>')
                small = call(p,'click');p.locator('#target').evaluate("e=>e.style.left='21px'")
                assert call(p,'point',small['target'],**small['point'])['ok']
                p.evaluate("target.outerHTML=target.outerHTML")
                assert not call(p,'point',small['target'],**small['point'])['ok']
                cases.append('six_pixel_target_survives_small_motion_and_rejects_replacement');p.close()

                for allow in (True, False):
                    p = page('<div draggable="true" id="source" style="position:absolute;left:10px;top:10px;width:60px;height:60px">Card</div>'
                             '<div id="dest" style="position:absolute;left:140px;top:10px;width:90px;height:90px">Drop</div>'
                             '<script>window.log=[];source.ondragstart=e=>{e.dataTransfer.setData("text/plain","card");log.push("start")};'
                             'source.ondragend=e=>log.push("end");dest.ondrop=e=>{e.preventDefault();log.push(e.dataTransfer.getData("text/plain"))}</script>')
                    p.locator('#dest').evaluate('(e,allow)=>{e.ondragover=evt=>{if(allow)evt.preventDefault()}}',allow)
                    source=call(p,'drag','#source');dest=call(p,'drag','#dest')
                    def phase(op, at):
                        return call(p,'drag_phase',source['target'],phase=op,destination=dest['target'],html=True,**at)
                    assert phase('start',source['point'])['ok'];assert phase('move',dest['point'])['ok']
                    end=phase('end',dest['point'])
                    assert end['ok']==allow and end['dispatched']
                    assert p.evaluate('log')==(['start','card','end'] if allow else ['start','end'])
                    cases.append('html_drop_transfers_once' if allow else 'refused_drop_reports_outcome_without_replay');p.close()

                p=page('<div id="target" style="position:absolute;left:80px;top:60px;width:12px;height:12px"></div>'
                       '<script>window.log=[];for(const n of ["pointerdown","pointermove","pointerup","click"]) target.addEventListener(n,e=>log.push([n,e.clientX]))</script>')
                knob=call(p,'drag');start=knob['point'];end={**start,'x':start['x']+3/640}
                for op,at in [('start',start),('move',end),('end',end)]:
                    assert call(p,'drag_phase',knob['target'],phase=op,html=False,**at)['ok']
                events=p.evaluate('log')
                assert [e[0] for e in events]==['pointerdown','pointermove','pointerup'] and events[-1][1]-events[0][1]==3,events
                cases.append('three_css_pixel_slider_motion_without_click');p.close()

                p=page('<button id="target" style="touch-action:manipulation" onclick="clicks++" ondblclick="doubles++">Twice</button>'
                       '<script>window.clicks=0;window.doubles=0</script>')
                ready=call(p,'double_click');ref=ready['target']
                assert call(p,'double_watch',ref,start=True)['ok']
                x,y=ready['point']['x']*640,ready['point']['y']*480
                p.touchscreen.tap(x,y);p.wait_for_timeout(65);p.touchscreen.tap(x,y);p.wait_for_timeout(340)
                assert call(p,'double_watch',ref,start=False)['ok']
                assert p.evaluate('[clicks,doubles]')==[2,1]
                cases.append('double_click_delivers_two_taps_and_one_dblclick');p.close()

                p=page('<button id="target" style="touch-action:none">Hold</button><script>window.press=[];'
                       'for(const n of ["pointerdown","pointerup"])target.addEventListener(n,e=>press.push([n,e.timeStamp]))</script>')
                hold=call(p,'hold');x,y=hold['point']['x']*640,hold['point']['y']*480
                cdp=p.context.new_cdp_session(p);cdp.send('Input.dispatchTouchEvent',{'type':'touchStart','touchPoints':[{'x':x,'y':y}]})
                p.wait_for_timeout(550);cdp.send('Input.dispatchTouchEvent',{'type':'touchEnd','touchPoints':[]})
                presses=p.evaluate('press')
                assert [e[0] for e in presses]==['pointerdown','pointerup'] and presses[1][1]-presses[0][1]>=500
                cases.append('long_press_followed_by_one_release');p.close()
                def enter(p, target='#target', **options):
                    result = call(p, 'type', target, **options)
                    if not result.get('staged'): return result
                    p.wait_for_timeout(60)
                    assert call(p, 'type_insert', '', text=options.get('text', ''))['ok']
                    p.wait_for_timeout(90)
                    return call(p, 'type_result', '', text=options.get('text', ''))
                for field in ('<input id="target" value="teh quick teh">', '<textarea id="target">teh quick teh</textarea>'):
                    p = page(field + '<script>window.log=[];target.oninput=e=>log.push([e.inputType,e.data,target.selectionStart])</script>')
                    value = lambda: p.evaluate('target.value')
                    assert enter(p, select='teh quick', text='the quick')['field'] == {'length':13,'caret':9,'before':'the quick','after':' teh'}
                    assert enter(p, select=' teh', text='')['ok'] and value() == 'the quick'
                    assert enter(p, at='end', text='!')['ok'] and enter(p, at='start', text='>')['ok'] and value() == '>the quick!'
                    p.evaluate('target.setSelectionRange(4,4)')
                    assert enter(p, '', text='-')['ok'] and value() == '>the- quick!' and p.evaluate('target.selectionStart') == 5
                    assert p.evaluate('log')[:2] == [['insertText','the quick',9],['deleteContentBackward',None,9]]
                    missing = enter(p, select='absent', text='x'); assert missing['code'] == 'text_not_found' and 'quick' in json.dumps(missing['field'])
                    assert enter(p, text='aa')['ok'] and enter(p, select='a', text='b')['code'] == 'ambiguous_text' and value() == 'aa'
                    p.close()
                cases.append('exact_text_and_caret_edits_in_form_fields')
                p = page('<input id="target" type="number" value="125"><input id="mail" type="email" value="a@b.test">'
                         '<input id="code" autocomplete="one-time-code" value="246810"><button id="none">x</button>')
                assert enter(p, select='2', text='3')['ok'] and p.evaluate('target.value') == '135'
                assert enter(p, '#mail', at='end', text='x')['ok'] and p.evaluate('mail.value') == 'a@b.testx'
                private = enter(p, '#code', at='end', text='1')
                assert private['ok'] and private['field'] == {'private':True} and '246810' not in json.dumps(private)
                p.evaluate('document.activeElement.blur()')
                assert call(p, 'type', '', text='x')['code'] == 'no_focused_field'
                p.evaluate('document.querySelector("#none").focus()')
                assert not call(p, 'key', '')['focused'], 'typing must not press the focused button'
                cases.append('fields_without_a_caret_and_private_fields'); p.close()
                p = page('<textarea id="target">note</textarea><input id="other">')
                assert call(p, 'key')['editing']; p.keyboard.press('Backspace'); assert p.evaluate('target.value') == 'not'
                state = call(p, 'field_state', ''); assert state['changed'] and state['field']['before'] == 'not' and not state['focus_moved']
                p.evaluate('target.setSelectionRange(1,1)'); assert call(p, 'key')['ok']; p.keyboard.press('Backspace')
                assert p.evaluate('target.value') == 'ot'
                assert call(p, 'key', select='o')['ok']; p.keyboard.press('Delete'); assert p.evaluate('target.value') == 't'
                assert call(p, 'key')['ok']; p.keyboard.press('Tab'); assert call(p, 'field_state', '')['focus_moved']
                cases.append('keys_start_where_a_person_would_and_report_the_result'); p.close()
                rich = '<div id="target" contenteditable="true"><p>First line</p><p>Secnd <b>bold</b></p></div>'
                p = page(rich); lines = lambda: p.evaluate('[...target.querySelectorAll("p")].map(e=>e.textContent)')
                assert [e['tag'] for e in call(p, 'snapshot')['elements']] == ['div'], 'an editor is one control, not its paragraphs'
                assert enter(p, select='Secnd', text='Second')['exact'] and lines() == ['First line','Second bold']
                assert enter(p, select='line\nSecond', text='')['ok'] and p.evaluate('target.innerText').split() == ['First','bold']
                assert enter(p, text='All new')['ok'] and p.evaluate('target.textContent') == 'All new'
                assert enter(p, text='')['ok'] and p.evaluate('target.textContent') == '' and enter(p, text='again')['exact']
                cases.append('rich_text_edits_across_nodes'); p.close()
                p = page('<div id="target" contenteditable="true"></div><script>for(const c of "abc"){const e=document.createElement("p");e.textContent=c.repeat(110000)+" "+c;target.append(e)}</script>')
                tail = lambda: p.evaluate('target.textContent.slice(-8)')
                assert enter(p, at='end', text=' end')['exact'] and tail() == 'cc c end'
                assert enter(p, '', text='!')['exact'] and tail() == 'c c end!'
                assert enter(p, select='c end!', text='z')['exact'] and tail() == 'cccccc z'
                assert enter(p, text='short')['exact'] and p.evaluate('target.textContent') == 'short'
                cases.append('long_rich_text_is_edited_to_its_real_end'); p.close()
                # The document lives in a model that learns its selection from selectionchange and handles beforeinput itself.
                p = page('<div id="target" contenteditable="true"></div><script>window.model="teh cat";let at=[0,0];const draw=()=>{target.textContent=model};draw();'
                         'document.addEventListener("selectionchange",()=>{const s=getSelection();if(target.contains(s.anchorNode)&&s.anchorNode.nodeType===3)at=[Math.min(s.anchorOffset,s.focusOffset),Math.max(s.anchorOffset,s.focusOffset)]});'
                         'target.addEventListener("beforeinput",e=>{e.preventDefault();const t=e.inputType==="insertText"?e.data:"";model=model.slice(0,at[0])+t+model.slice(at[1]);at=[at[0]+t.length,at[0]+t.length];draw()})</script>')
                assert enter(p, select='teh', text='the')['exact'] and p.evaluate('model') == 'the cat'
                assert enter(p, select=' cat', text='')['ok'] and p.evaluate('model') == 'the'
                assert enter(p, at='end', text=' dog')['ok'] and p.evaluate('model') == 'the dog'
                cases.append('model_owned_editor_keeps_its_model_in_step'); p.close()
                chip = '<span contenteditable="false">@alice</span>'; dot = '<img alt="" width="9" height="9" src="data:image/gif;base64,R0lGODlhAQABAAAAACw=">'
                for body in (chip + ' hello', 'hello ' + chip, chip + ' hi ' + chip, '<p>' + chip + '</p><p>x</p>', dot + 'hello' + dot, chip):
                    p = page('<div id="target" contenteditable="true">' + body + '</div>'); whole = lambda: p.evaluate('[target.textContent.trim(),target.querySelectorAll("img,[contenteditable=false]").length]')
                    typed = enter(p, text='new'); assert typed['ok'] and typed['exact'] and whole() == ['new', 0], (body, typed, whole()); p.close()
                    p = page('<div id="target" contenteditable="true">' + body + '</div>'); before = p.evaluate('target.textContent')
                    assert enter(p, at='end', text='Z')['ok'] and enter(p, at='start', text='A')['ok']
                    assert p.evaluate('target.innerText.trim().replace(/\\s+/g," ")') == 'A' + ' '.join(before.replace('@alicex', '@alice x').split()) + 'Z', (body, p.evaluate('target.innerHTML')); p.close()
                p = page('<div id="target" contenteditable="true"><p id="first">one</p><p>two</p></div>')
                assert enter(p, '#first', text='1')['ok'] and [x for x in p.evaluate('target.innerText').split('\n') if x] == ['1','two'], 'a paragraph named as the target is replaced alone'
                p.close(); p = page('<div id="target" contenteditable="true">\n  <p>one</p>\n  <p>two</p>\n</div>')
                laid = enter(p, at='end', text='!'); assert laid['field'] == {'length':8,'caret':8,'before':'one\ntwo!','after':''} and p.evaluate('target.children[1].textContent') == 'two!', laid
                p.close(); p = page('<div id="target" contenteditable="true">' + chip + ' hello</div><script>target.addEventListener("beforeinput",e=>{e.preventDefault();target.lastChild.data=e.data})</script>')
                kept = enter(p, text='new'); assert kept['ok'] and not kept['exact'], 'a mention the editor kept is not an exact replacement'
                cases.append('mentions_and_images_at_the_edges_belong_to_the_field'); p.close()
                # Draft ignores beforeinput, takes text from textInput and selections from cut, and breaks when the page is edited under it.
                p = page('<div id="target" contenteditable="true"><p>one</p><p>two</p></div><script>window.log=[];'
                         'target.addEventListener("textInput",e=>{e.preventDefault();log.push(["text",e.data]);target.innerHTML="<p>"+e.data+"</p>"});'
                         'target.addEventListener("cut",e=>{e.preventDefault();log.push(["cut",getSelection().toString().split(/\\n+/).join("|")]);target.innerHTML="<p><br></p>"})</script>')
                assert enter(p, text='three')['exact'] and enter(p, text='')['exact'] and p.evaluate('log') == [['text','three'],['cut','three']]
                p.close(); p = page('<div id="target" contenteditable="true">a</div><script>target.addEventListener("textInput",e=>document.execCommand("insertText",false,e.data))</script>')
                assert enter(p, at='end', text='b')['exact'] and p.evaluate('target.textContent') == 'ab', 'an engine that enters the text itself must not do it twice'
                cases.append('older_editors_receive_typing_and_cutting_events'); p.close()
                p = page('<div id="target" contenteditable="true">fixed</div><script>target.addEventListener("beforeinput",e=>e.preventDefault())</script>')
                refused = enter(p, text='changed'); assert not refused['ok'] and refused['code'] == 'text_not_accepted' and refused['field']['selected'] == 'fixed'
                p.evaluate('target.textContent="foo bar"')
                for text in ('foobar', 'foo  bar', 'foo bar '):
                    refused = enter(p, text=text); assert refused.get('code') == 'text_not_accepted', (text, refused)
                assert enter(p, text='foo bar')['ok'], 'text that is already there needs no change'
                cases.append('refused_text_is_not_reported_as_typed'); p.close()
                p = page('<div id="target" contenteditable="true">abc</div><script>window.saved="abc";target.addEventListener("input",()=>held=target.textContent);'
                         'var held=null;document.addEventListener("selectionchange",()=>{if(held!==null){saved=held;held=null}})</script>')
                assert call(p, 'key', at='start')['ok']; p.wait_for_timeout(60); p.keyboard.press('Delete'); p.wait_for_timeout(60)
                call(p, 'field_state', ''); assert [p.evaluate('saved'), p.evaluate('target.textContent')] == ['abc','bc']
                call(p, 'field_state', '', text='Delete'); assert p.evaluate('saved') == 'bc'
                cases.append('a_forward_delete_reaches_editors_that_wait_for_a_selection'); p.close()
                rows = lambda: p.evaluate('target.innerText').replace('\n\n', '\n').rstrip('\n').split('\n')
                for blank in ('<div>first</div><div><br></div>', 'first<br><br>', '<p>first</p><p><span><br></span></p>'):
                    p = page('<style>p{margin:0}</style><div id="target" contenteditable="true">' + blank + '</div>')
                    typed = enter(p, at='end', text='second'); assert typed['ok'] and typed['exact'] and rows() == ['first','second'], (blank, typed, rows()); p.close()
                    p = page('<style>p{margin:0}</style><div id="target" contenteditable="true">' + blank + '</div>')
                    assert call(p, 'key', at='end')['ok']; p.keyboard.press('Backspace'); assert p.evaluate('target.textContent') == 'first', blank
                    p.keyboard.type('!'); assert rows() == ['first!'], (blank, rows()); p.close()
                p = page('<div id="target" contenteditable="true"><div>a</div><div><br></div><div>b</div></div>')
                p.evaluate('getSelection().collapse(target.children[1],0)'); assert call(p, 'field_state', '')['field'] == {'length':4,'caret':2,'before':'a\n','after':'\nb'}
                assert enter(p, '', text='x')['exact'] and rows() == ['a','x','b'] and enter(p, text='all')['exact'] and rows() == ['all']
                p.evaluate('target.innerHTML="<div><br></div><div>a</div><div>b<br>c</div>"')
                assert enter(p, select='b\nc', text='d')['exact'] and rows() == ['', 'a', 'd'] and enter(p, at='start', text='top')['ok'] and rows() == ['top','a','d']
                p.evaluate('target.innerHTML="<div><br></div><div>a</div><div>b<br>c</div>"')
                assert enter(p, select='\nc', text='')['ok'] and rows() == ['', 'a', 'b'] and enter(p, text='all')['exact'] and rows() == ['all']
                cases.append('blank_lines_in_rich_text_keep_their_place'); p.close()
                p = page('<div id="target" tabindex="0" style="width:200px;height:40px"></div><script>const c=new EditContext({text:"let a"});target.editContext=c;c.updateSelection(5,5);'
                         'window.doc="let a";c.addEventListener("textupdate",e=>{doc=doc.slice(0,e.updateRangeStart)+e.text+doc.slice(e.updateRangeEnd)})</script>')
                p.evaluate('target.focus()')
                assert enter(p, '', text=' = 1')['ok'] and p.evaluate('doc') == 'let a = 1'
                assert enter(p, text='x')['code'] == 'caret_unavailable' and p.evaluate('doc') == 'let a = 1'
                cases.append('edit_context_editor_receives_text_at_its_caret'); p.close()
                p = page('<style>body{margin:0}</style><canvas id="target" width="300" height="200"></canvas><div id="pane" style="height:100px;overflow:auto"><div style="height:900px"></div></div>'
                         '<script>window.hit=null;target.onclick=e=>hit=[e.offsetX,e.offsetY]</script>')
                ready = call(p, 'click', '', x=123, y=45); p.touchscreen.tap(ready['point']['x']*640, ready['point']['y']*480)
                assert [round(n) for n in p.evaluate('hit')] == [123,45]
                assert call(p, 'click', '', x=640, y=45)['code'] == 'outside_viewport'
                assert call(p, 'scroll', '', x=100, y=250, delta_y=130)['after']['y'] == 130 and p.evaluate('pane.scrollTop') == 130
                assert call(p, 'scroll', '#pane', delta_y=-30)['after']['y'] == 100
                cases.append('exact_points_and_scroll_distance')
                # Some WebViews report two clicks and no dblclick; the added event belongs where the taps were.
                ref = call(p, 'double_click', '', x=40, y=30)['target']; assert call(p, 'double_watch', ref, start=True)['ok']
                p.evaluate('void(target.ondblclick=e=>hit=[e.offsetX,e.offsetY])')
                p.evaluate('for(let i=0;i<2;i++)target.dispatchEvent(new MouseEvent("click",{bubbles:true,clientX:40,clientY:30}))')
                assert call(p, 'double_watch', ref, start=False)['ok'] and p.evaluate('hit') == [40,30], p.evaluate('hit')
                cases.append('a_double_click_lands_on_its_point'); p.close()
                p = page('<style>body{margin:0}button,input{display:block;width:200px;height:50px;box-sizing:border-box}</style>'
                         '<button id="target"><b>Keep</b></button><button id="other">Delete</button><input id="name" value="a"><input id="next" value="b">')
                for operation in ('click', 'double_click', 'hold', 'hover', 'swipe', 'drag', 'scroll', 'key'):
                    wrong = call(p, operation, x=40, y=70); assert wrong.get('code') == 'point_outside_target', (operation, wrong)
                inside = call(p, 'click', x=40, y=20); assert inside['ok'] and inside['target'] == call(p, 'click')['target']
                assert enter(p, '#name', text='x', x=40, y=170)['code'] == 'point_outside_target' and p.evaluate('[...document.querySelectorAll("input")].map(e=>e.value)') == ['a','b']
                assert enter(p, '#name', text='x', x=40, y=120)['ok'] and p.evaluate('document.querySelector("#name").value') == 'x'
                cases.append('a_point_never_leaves_its_named_target'); p.close()
                p = page('<iframe id="frame" style="width:300px;height:120px;border:0" srcdoc="<body style=margin:0><textarea id=inner style=width:280px;height:100px>in</textarea>"></iframe>')
                p.frame_locator('#frame').locator('#inner').wait_for()
                box = p.locator('#frame').bounding_box(); p.touchscreen.tap(box['x']+150, box['y']+60)
                focus = call(p, 'key', ''); assert focus['focused'] and not focus['editing']; p.keyboard.press('End'); p.keyboard.type('side')
                assert p.frame_locator('#frame').locator('#inner').input_value() == 'inside'
                cases.append('keyboard_reaches_a_field_inside_a_frame'); p.close()
                proof = {'status':'PASS','cases':cases,'count':len(cases),'chromium':browser.version,
                         'productionDomScripts':True,'inputDriver':'Playwright touch on prepared production coordinates',
                         'androidWebViewTested':False,'network':'All requests intercepted locally; no external forms submitted.',
                         'productionInputs':{str(p.relative_to(ROOT)):hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs}}
                browser.close()
        finally:
            bridge.stdin.close()
            try: bridge.wait(timeout=5)
            except subprocess.TimeoutExpired: bridge.kill(); bridge.wait()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(proof, indent=2) + '\n'); print(json.dumps(proof, indent=2))


if __name__ == '__main__':
    main()
