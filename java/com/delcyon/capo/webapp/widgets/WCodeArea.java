package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.WTextArea;

/**
 * A text box the browser turns into an Ace editor in a mode (xml, sh, yaml...), as FeatureBase's XmlCodeArea does: what
 * is typed goes back to the text box, so {@link #getText()} is what was typed, and text set here is shown in the
 * editor. If Ace doesn't load, it stays a plain text box.
 */
public class WCodeArea extends WTextArea
{
    private final String mode;
    private final int heightPixels;

    public WCodeArea(String text, String mode, int heightPixels)
    {
        super(text == null ? "" : text);
        this.mode = mode;
        this.heightPixels = heightPixels;
        setAttributeValue("spellcheck", "false");
        doJavaScript("(function(){var ta=document.getElementById('" + getId() + "');if(!ta||ta._ace)return;"
                + "function go(n){if(typeof ace==='undefined'||!ace.edit){if(n>0)setTimeout(function(){go(n-1);},50);return;}"
                + "if(!ace.config.get('basePath'))ace.config.set('basePath','/wr/ace');"
                + "var host=document.createElement('div');host.style.width='100%';host.style.height='" + this.heightPixels + "px';"
                + "host.style.border='1px solid #ccc';ta.parentNode.insertBefore(host,ta);ta.style.display='none';"
                + "var e=ace.edit(host);e.setTheme('ace/theme/textmate');e.session.setMode('ace/mode/" + this.mode + "');"
                + "e.setOptions({fontSize:'12px',showPrintMargin:false,useSoftTabs:true,tabSize:4,placeholder:ta.placeholder||''});"
                + "e.setValue(ta.value||'',-1);e.session.on('change',function(){ta.value=e.getValue();"
                + "ta.dispatchEvent(new Event('input',{bubbles:true}));});ta._ace=e;}"
                + "go(100);})();");
    }

    /** the text, shown in the editor too */
    @Override
    public void setText(String text)
    {
        super.setText(text);
        doJavaScript("(function(){var ta=document.getElementById('" + getId() + "');"
                + "if(ta&&ta._ace&&ta._ace.getValue()!==ta.value)ta._ace.setValue(ta.value,-1);})();");
    }
}
