/*
 * Syntax highlighting for files shown as text - as FeatureBase highlights its code blocks, through Ace (/wr/ace): a
 * file's text (an element marked .capo-hl) and each side of a diff (a .diff table marked .capo-hl) are colored by
 * Ace's tokenizer for the file's kind. The kind is the element's data-ace-mode, or Ace's own modelist from its
 * data-ace-path (a few /etc files it doesn't know by name are named here); a kind Ace hasn't got, or plain text, is
 * left as it is. Ace has no mode for "Key value" files (sshd_config, postfix, fstab, hosts, most .conf files): those
 * get capo_conf, defined here as an Ace mode. Ace's token classes (ace_comment, ace_keyword...) are colored in
 * local.css. Only spans are added around the text already there - it's never parsed as markup - so a diff's own marks
 * (the changed part of a line) stay. Done as each one appears, on the first load or when the server draws it later.
 */
(function ()
{
    if (window.capoHighlight)
    {
        return;
    }

    /** files Ace's modelist doesn't know by name: [pattern on the path, Ace's mode] - the first that matches */
    var HINTS = [
        [/\/etc\/nginx\/.*\.conf$|\/nginx\.conf$/, 'nginx'],
        [/\/etc\/(httpd|apache2)\/.*\.conf$/, 'apache_conf'],
        [/\.(service|socket|timer|mount|automount|path|slice|target|repo|network|netdev|link)$|\/systemd\/.*\.conf$/, 'ini'],
        [/\/etc\/(sysconfig|default)\/[^\/]+$|\/\.(bashrc|bash_profile|profile|zshrc)$|\/etc\/profile(\.d\/.*)?$|\/etc\/bashrc$/, 'sh'],
        [/\/(sshd?_config|ssh_config\.d\/.*|sshd_config\.d\/.*)$/, 'capo_conf'],
        [/\/postfix\/(main|master)\.cf$|\.cf$|\.cnf$|\/etc\/(fstab|hosts|hosts\.(allow|deny)|resolv\.conf|exports|crontab|cron\.d\/.*|sudoers|sudoers\.d\/.*|security\/.*|sysctl\.d\/.*|modprobe\.d\/.*|logrotate\.d\/.*|selinux\/config|environment|services|protocols|shells|login\.defs)$/, 'capo_conf'],
        [/\.(ya?ml)$/, 'yaml'],
        [/\.(xml|xsl|xslt|xsd)$/, 'xml']
    ];

    /** "Key value" and "key = value" files: comments, [sections], the key, then its value's strings, numbers, words like yes/no and $variables */
    function defineConf()
    {
        ace.define('ace/mode/capo_conf', ['require', 'exports', 'module', 'ace/lib/oop', 'ace/mode/text', 'ace/mode/text_highlight_rules'], function (require, exports)
        {
            var oop = require('ace/lib/oop');
            var TextMode = require('ace/mode/text').Mode;
            var Rules = require('ace/mode/text_highlight_rules').TextHighlightRules;
            var ConfRules = function ()
            {
                var value = [
                    { token: 'comment', regex: '\\s#.*$' },
                    { token: 'string', regex: '"(?:[^"\\\\]|\\\\.)*"|\'[^\']*\'' },
                    { token: 'variable', regex: '\\$\\{[^}]*\\}|\\$\\w+|%[a-zA-Z]' },
                    { token: 'constant.language', regex: '\\b(?:yes|no|true|false|on|off|none|any|all|enabled|disabled|enforcing|permissive)(?![\\w.-])', caseInsensitive: true },
                    //a word with a letter in it (a UUID, a name with digits) is plain, not numbers
                    { token: 'text', regex: '[\\w.-]*[A-Za-z_][\\w.-]*' },
                    { token: 'constant.numeric', regex: '\\d+(?:[.:]\\d+)*(?:/\\d+)?(?![\\w-])' },
                    { token: 'text', regex: '$', next: 'start' },
                    { defaultToken: 'text' }
                ];
                this.$rules = {
                    start: [
                        { token: 'comment', regex: '^\\s*[#;!].*$' },
                        { token: 'entity.name.tag', regex: '^\\s*\\[[^\\]]*\\]' },
                        { token: ['keyword.other', 'text', 'keyword.operator'], regex: '^(\\s*[^\\s=:#;\\[][^\\s=:]*)(\\s*)([=:]?)', next: 'value' },
                        { defaultToken: 'text' }
                    ],
                    value: value
                };
            };
            oop.inherits(ConfRules, Rules);
            var Mode = function ()
            {
                this.HighlightRules = ConfRules;
            };
            oop.inherits(Mode, TextMode);
            Mode.prototype.lineCommentStart = '#';
            Mode.prototype.$id = 'ace/mode/capo_conf';
            exports.Mode = Mode;
        });
    }

    function whenAce(go)
    {
        (function wait(n)
        {
            if (window.ace && window.ace.config)
            {
                if (!ace.config.get('basePath'))
                {
                    ace.config.set('basePath', '/wr/ace');
                }
                defineConf();
                go();
            }
            else if (n > 0)
            {
                setTimeout(function () { wait(n - 1); }, 100);
            }
        })(100);
    }

    /** Ace's mode for an element: given, a hint, Ace's modelist, or #! - null for plain text */
    function modeFor(element, firstLine, done)
    {
        var given = element.getAttribute('data-ace-mode');
        if (given)
        {
            done(given === 'text' ? null : given);
            return;
        }
        var path = element.getAttribute('data-ace-path') || '';
        for (var index = 0; index < HINTS.length; index++)
        {
            if (HINTS[index][0].test(path))
            {
                done(HINTS[index][1]);
                return;
            }
        }
        ace.config.loadModule('ace/ext/modelist', function (modelist)
        {
            var name = path ? modelist.getModeForPath(path).name : 'text';
            //a .conf is "Key value" more often than ini
            if (name === 'ini' && /\.conf$/.test(path))
            {
                name = 'capo_conf';
            }
            if (name === 'text' && /^#!.*\b(ba|z|k)?sh\b/.test(firstLine || ''))
            {
                name = 'sh';
            }
            done(name === 'text' ? null : name);
        });
    }

    function tokenizerFor(mode, done)
    {
        ace.config.loadModule('ace/mode/' + mode, function (module)
        {
            try
            {
                done(new module.Mode().getTokenizer());
            }
            catch (e)
            {
                //no such mode: left plain
            }
        });
    }

    /** the cell's or block's text nodes, in order, with where each starts in its text - a <br> counts as one, a line's end */
    function textNodes(root)
    {
        var nodes = [];
        var at = 0;
        var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT, null);
        for (var node = walker.nextNode(); node; node = walker.nextNode())
        {
            if (node.nodeType === 3)
            {
                nodes.push({ node: node, start: at });
                at += node.nodeValue.length;
            }
            else if (node.tagName === 'BR')
            {
                at += 1;
            }
        }
        return nodes;
    }

    /** its text as shown: JWt draws a plain text's line ends as <br> */
    function shownText(root)
    {
        var text = '';
        var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT, null);
        for (var node = walker.nextNode(); node; node = walker.nextNode())
        {
            text += node.nodeType === 3 ? node.nodeValue : node.tagName === 'BR' ? '\n' : '';
        }
        return text;
    }

    /** colored already */
    function colored(root)
    {
        return root.querySelector('span[class^="ace_"]') !== null;
    }

    /** each token of a line - [start, end) in the root's text, from offset - wrapped in a span of its classes */
    function wrap(root, offset, tokens)
    {
        var at = offset;
        var ranges = [];
        tokens.forEach(function (token)
        {
            var end = at + token.value.length;
            if (token.type && token.type !== 'text' && token.value.trim() !== '')
            {
                ranges.push([at, end, 'ace_' + token.type.split('.').join(' ace_')]);
            }
            at = end;
        });
        //from the last, so the earlier ones' offsets stay right
        for (var index = ranges.length - 1; index >= 0; index--)
        {
            wrapRange(root, ranges[index][0], ranges[index][1], ranges[index][2]);
        }
    }

    function wrapRange(root, start, end, classes)
    {
        textNodes(root).forEach(function (one)
        {
            var node = one.node;
            var nodeEnd = one.start + node.nodeValue.length;
            var from = Math.max(start, one.start);
            var to = Math.min(end, nodeEnd);
            if (from >= to)
            {
                return;
            }
            var middle = node;
            if (from > one.start)
            {
                middle = node.splitText(from - one.start);
            }
            if (to < nodeEnd)
            {
                middle.splitText(to - from);
            }
            var span = document.createElement('span');
            span.className = classes;
            middle.parentNode.insertBefore(span, middle);
            span.appendChild(middle);
        });
    }

    /** a file's text: each line tokenized, the state carried from line to line */
    function block(element)
    {
        var text = shownText(element);
        if (text.length > 2000000)
        {
            return;
        }
        modeFor(element, text.split('\n', 1)[0], function (mode)
        {
            if (!mode)
            {
                return;
            }
            tokenizerFor(mode, function (tokenizer)
            {
                if (shownText(element) !== text || colored(element))
                {
                    return;
                }
                var state = 'start';
                var offset = 0;
                var lines = text.split('\n');
                var all = [];
                lines.forEach(function (line)
                {
                    var read = tokenizer.getLineTokens(line, state);
                    state = read.state;
                    all.push([offset, read.tokens]);
                    offset += line.length + 1;
                });
                for (var index = all.length - 1; index >= 0; index--)
                {
                    wrap(element, all[index][0], all[index][1]);
                }
            });
        });
    }

    /** a side-by-side diff: each side's lines (columns 1 and 3), the state carried down each side */
    function diff(table)
    {
        var rows = Array.prototype.slice.call(table.rows, 1);
        var first = rows.length && rows[0].cells.length > 1 ? rows[0].cells[1].textContent : '';
        modeFor(table, first, function (mode)
        {
            if (!mode)
            {
                return;
            }
            tokenizerFor(mode, function (tokenizer)
            {
                [1, 3].forEach(function (column)
                {
                    var state = 'start';
                    rows.forEach(function (row)
                    {
                        var cell = row.cells[column];
                        if (!cell || cell.className.indexOf('linenumber') >= 0 || colored(cell))
                        {
                            return;
                        }
                        var line = cell.textContent;
                        //a blank across from another side's lines isn't a line of this side
                        if (line === '' && /addition|deletion/.test(cell.className) && cell.className.indexOf(column === 1 ? 'base_addition' : 'mod_deletion') >= 0)
                        {
                            return;
                        }
                        var read = tokenizer.getLineTokens(line, state);
                        state = read.state;
                        wrap(cell, 0, read.tokens);
                    });
                });
            });
        });
    }

    function highlight(element)
    {
        if (element._capoHl)
        {
            return;
        }
        element._capoHl = true;
        try
        {
            if (element.tagName === 'TABLE')
            {
                diff(element);
            }
            else
            {
                block(element);
            }
        }
        catch (e)
        {
            //left plain
        }
    }

    function scan(root)
    {
        if (root.nodeType !== 1 && root.nodeType !== 9)
        {
            return;
        }
        if (root.matches && root.matches('.capo-hl'))
        {
            highlight(root);
        }
        root.querySelectorAll('.capo-hl').forEach(highlight);
    }

    window.capoHighlight = scan;
    whenAce(function ()
    {
        scan(document);
        new MutationObserver(function (changes)
        {
            changes.forEach(function (change)
            {
                change.addedNodes.forEach(scan);
                //the server sets a shown text again in place: highlighted again
                if (change.type === 'characterData' || (change.target && change.target.classList && change.target.classList.contains('capo-hl')))
                {
                    var marked = change.target.nodeType === 1 ? change.target : change.target.parentElement;
                    var hl = marked && marked.closest ? marked.closest('.capo-hl') : null;
                    if (hl && hl._capoHl && colored(hl) === false)
                    {
                        hl._capoHl = false;
                        highlight(hl);
                    }
                }
            });
        }).observe(document.body, { childList: true, subtree: true, characterData: true });
    });
})();
