"use strict";
// This sandboxed document has no access to the login form or native messaging port.
const reply = data => parent.postMessage(data, "*");
addEventListener("message", function begin(event) {
  if (event.source !== parent || !event.data?.gt) return;
  removeEventListener("message", begin);
  const {gt, challenge} = event.data;
  const script = document.createElement("script");
  script.src = "https://static.geetest.com/static/tools/gt.js";
  script.onerror = () => reply({error:true});
  script.onload = () => {
    if (!window.initGeetest) return reply({error:true});
    window.initGeetest({gt, challenge, new_captcha:true, offline:false, https:true,
      protocol:"https://", product:"bind", width:"100%", lang:"zh-cn"}, widget => {
      widget.onReady(() => { document.getElementById("challenge").textContent = ""; widget.verify(); })
        .onError(() => reply({error:true})).onClose(() => reply({closed:true}))
        .onSuccess(() => reply({proof:widget.getValidate()}));
    });
  };
  document.head.appendChild(script);
});
reply({ready:true});
