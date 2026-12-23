/*
 * Capo's data tables: every table with a header row (a <thead>) is sortable, its columns movable (drag a header onto
 * another), resizable (drag a header's right edge; double-click it to let them size themselves again) and hideable
 * (right-click a header). What's chosen is kept in the browser, per table - a table is known by its columns' names -
 * and put back each time the page draws it again. Tables inside .capo-plain (diffs) are left alone.
 *
 * The page's tables are drawn and redrawn by the server (JWt): rows are added, removed and changed by their ids, so
 * moving them around here is safe; a row the server adds comes in its own order and is put in place when it's seen.
 */
(function ()
{
    if (window.capoTables)
    {
        return;
    }
    var STORE = 'capo-table:';
    var pending = new Set();
    var scheduled = false;
    var observer;

    // ------------------------------------------------------------ state, kept per table

    function headerRow(table)
    {
        var head = table.tHead;
        return head && head.rows.length ? head.rows[head.rows.length - 1] : null;
    }

    function names(table)
    {
        var row = headerRow(table);
        var byColumn = [];
        Array.prototype.forEach.call(row.cells, function (cell)
        {
            byColumn[+cell.dataset.col] = cell.dataset.capoName;
        });
        return byColumn;
    }

    function storeKey(table)
    {
        return STORE + names(table).join('|');
    }

    function load(table)
    {
        try
        {
            var stored = JSON.parse(localStorage.getItem(storeKey(table)) || '{}');
            stored.order = stored.order || [];
            stored.widths = stored.widths || {};
            stored.hidden = stored.hidden || [];
            return stored;
        }
        catch (notJSON)
        {
            return { order: [], widths: {}, hidden: [] };
        }
    }

    function save(table, state)
    {
        try
        {
            localStorage.setItem(storeKey(table), JSON.stringify(state));
        }
        catch (full)
        {
            //it works for this page anyway
        }
    }

    // ------------------------------------------------------------ finding and tagging

    function wanted(table)
    {
        return table.tHead && headerRow(table) && headerRow(table).cells.length > 0 && !table.closest('.capo-plain') && !table.classList.contains('capo-plain');
    }

    /** each cell knows the column it was drawn in; rows the server added since are tagged as they come */
    function tag(table)
    {
        var header = headerRow(table);
        var columns = header.cells.length;
        if (header.dataset.capoTagged !== 'yes' || Array.prototype.some.call(header.cells, function (cell) { return cell.dataset.col === undefined; }))
        {
            Array.prototype.forEach.call(header.cells, function (cell, index)
            {
                cell.dataset.col = index;
                cell.dataset.capoName = (cell.textContent || '').trim() || ('#' + index);
            });
            header.dataset.capoTagged = 'yes';
        }
        Array.prototype.forEach.call(table.tBodies, function (body)
        {
            Array.prototype.forEach.call(body.rows, function (row)
            {
                if (row.dataset.capoTagged === 'yes')
                {
                    return;
                }
                if (row.cells.length === columns && !Array.prototype.some.call(row.cells, function (cell) { return cell.colSpan > 1; }))
                {
                    Array.prototype.forEach.call(row.cells, function (cell, index)
                    {
                        cell.dataset.col = index;
                    });
                    row.dataset.capoTagged = 'yes';
                }
                else
                {
                    row.dataset.capoTagged = 'odd';
                }
            });
        });
    }

    // ------------------------------------------------------------ putting the chosen layout back

    function columnOrder(table, state)
    {
        var byColumn = names(table);
        var order = [];
        state.order.forEach(function (name)
        {
            var column = byColumn.indexOf(name);
            if (column >= 0 && order.indexOf(column) < 0)
            {
                order.push(column);
            }
        });
        byColumn.forEach(function (name, column)
        {
            if (order.indexOf(column) < 0)
            {
                order.splice(Math.min(column, order.length), 0, column);
            }
        });
        return order;
    }

    function arrange(row, order)
    {
        var cells = row.cells;
        var inOrder = cells.length === order.length;
        for (var index = 0; inOrder && index < cells.length; index++)
        {
            inOrder = +cells[index].dataset.col === order[index];
        }
        if (inOrder)
        {
            return;
        }
        var byColumn = {};
        Array.prototype.forEach.call(cells, function (cell)
        {
            byColumn[cell.dataset.col] = cell;
        });
        order.forEach(function (column)
        {
            if (byColumn[column])
            {
                row.appendChild(byColumn[column]);
            }
        });
    }

    function value(cell)
    {
        if (!cell)
        {
            return '';
        }
        if (cell.dataset.sort !== undefined)
        {
            return cell.dataset.sort;
        }
        var box = cell.querySelector('input[type=checkbox]');
        var text = (cell.textContent || '').trim();
        return box && text === '' ? (box.checked ? '1' : '0') : text;
    }

    var NUMBER = /^[-+]?[\d,]*\.?\d+\s*(%|s|ms|[KMGT]i?B|B)?$/;

    function compare(left, right)
    {
        if (left === right)
        {
            return 0;
        }
        //nothing sorts last
        if (left === '' || left === '\u2014')
        {
            return 1;
        }
        if (right === '' || right === '\u2014')
        {
            return -1;
        }
        if (NUMBER.test(left) && NUMBER.test(right))
        {
            return parseFloat(left.replace(/,/g, '')) - parseFloat(right.replace(/,/g, ''));
        }
        return left.localeCompare(right, undefined, { numeric: true, sensitivity: 'base' });
    }

    function sortRows(table, state)
    {
        var header = headerRow(table);
        Array.prototype.forEach.call(table.tBodies, function (body)
        {
            var rows = Array.prototype.slice.call(body.rows);
            var sortable = rows.filter(function (row) { return row.dataset.capoTagged === 'yes'; });
            var others = rows.filter(function (row) { return row.dataset.capoTagged !== 'yes'; });
            //the server's own order, to go back to
            var next = body.dataset.capoDrawnNext ? +body.dataset.capoDrawnNext : 0;
            sortable.forEach(function (row)
            {
                if (row.dataset.capoDrawn === undefined)
                {
                    row.dataset.capoDrawn = next++;
                }
            });
            body.dataset.capoDrawnNext = next;
            var column = state.sort ? names(table).indexOf(state.sort.name) : -1;
            var wanted = sortable.slice();
            if (column >= 0)
            {
                var direction = state.sort.dir === 'desc' ? -1 : 1;
                wanted.sort(function (a, b)
                {
                    var found = compare(value(cellOf(a, column)), value(cellOf(b, column)));
                    return found === 0 ? (+a.dataset.capoDrawn) - (+b.dataset.capoDrawn) : direction * found;
                });
            }
            else
            {
                wanted.sort(function (a, b) { return (+a.dataset.capoDrawn) - (+b.dataset.capoDrawn); });
            }
            wanted = wanted.concat(others);
            var inOrder = wanted.every(function (row, index) { return rows[index] === row; });
            if (!inOrder)
            {
                wanted.forEach(function (row) { body.appendChild(row); });
            }
        });
        //which way it's sorted, on its header
        Array.prototype.forEach.call(header.cells, function (cell)
        {
            var mark = cell.querySelector(':scope > .capo-sort');
            var sorted = state.sort && state.sort.name === cell.dataset.capoName;
            if (sorted && !mark)
            {
                mark = document.createElement('span');
                mark.className = 'capo-sort';
                cell.appendChild(mark);
            }
            if (mark)
            {
                mark.textContent = sorted ? (state.sort.dir === 'desc' ? '\u25bc' : '\u25b2') : '';
            }
        });
    }

    function cellOf(row, column)
    {
        for (var index = 0; index < row.cells.length; index++)
        {
            if (+row.cells[index].dataset.col === column)
            {
                return row.cells[index];
            }
        }
        return null;
    }

    function apply(table)
    {
        if (!table.isConnected || !wanted(table))
        {
            return;
        }
        table.classList.add('capo-table');
        tag(table);
        var state = load(table);
        var order = columnOrder(table, state);
        var rows = [headerRow(table)];
        Array.prototype.forEach.call(table.tBodies, function (body)
        {
            Array.prototype.forEach.call(body.rows, function (row)
            {
                if (row.dataset.capoTagged === 'yes')
                {
                    rows.push(row);
                }
            });
        });
        rows.forEach(function (row) { arrange(row, order); });
        //hidden columns, and widths
        var hidden = state.hidden.map(function (name) { return names(table).indexOf(name); });
        rows.forEach(function (row)
        {
            Array.prototype.forEach.call(row.cells, function (cell)
            {
                cell.classList.toggle('capo-hidden', hidden.indexOf(+cell.dataset.col) >= 0);
            });
        });
        var sized = Object.keys(state.widths).length > 0;
        if (sized)
        {
            var total = 0;
            Array.prototype.forEach.call(headerRow(table).cells, function (cell)
            {
                var width = state.widths[cell.dataset.capoName];
                if (width && !cell.classList.contains('capo-hidden'))
                {
                    cell.style.width = width + 'px';
                    total += width;
                }
            });
            table.style.tableLayout = 'fixed';
            table.style.width = total + 'px';
        }
        else if (table.dataset.capoSized === 'yes')
        {
            table.style.tableLayout = '';
            table.style.width = '';
            Array.prototype.forEach.call(headerRow(table).cells, function (cell) { cell.style.width = ''; });
        }
        table.dataset.capoSized = sized ? 'yes' : '';
        sortRows(table, state);
        enhance(table);
    }

    // ------------------------------------------------------------ what a header does

    function enhance(table)
    {
        Array.prototype.forEach.call(headerRow(table).cells, function (cell)
        {
            if (cell.dataset.capoEnhanced === 'yes')
            {
                return;
            }
            cell.dataset.capoEnhanced = 'yes';
            var named = cell.dataset.capoName.charAt(0) !== '#';
            if (named)
            {
                cell.title = (cell.title ? cell.title + '\n' : '') + 'Click to sort; drag to move the column; drag its right edge to resize; right-click for more';
                cell.classList.add('capo-sortable');
                cell.draggable = true;
            }
            var handle = document.createElement('div');
            handle.className = 'capo-resize';
            handle.title = 'Drag to resize; double-click to size the columns to fit again';
            cell.appendChild(handle);
            handle.addEventListener('mousedown', function (event) { resize(event, table, cell); });
            handle.addEventListener('click', function (event) { event.stopPropagation(); });
            handle.addEventListener('dblclick', function (event)
            {
                event.stopPropagation();
                var state = load(table);
                state.widths = {};
                save(table, state);
                apply(table);
            });
            cell.addEventListener('click', function (event)
            {
                //the click that ends dragging an edge isn't a sort
                if (!named || event.target.closest('input, button, a, select, textarea, .capo-resize') || event.target.closest('th') !== cell || Date.now() - (+table.dataset.capoResized || 0) < 400)
                {
                    return;
                }
                var state = load(table);
                var name = cell.dataset.capoName;
                if (!state.sort || state.sort.name !== name)
                {
                    state.sort = { name: name, dir: 'asc' };
                }
                else if (state.sort.dir === 'asc')
                {
                    state.sort.dir = 'desc';
                }
                else
                {
                    delete state.sort;
                }
                save(table, state);
                apply(table);
                settle();
            });
            cell.addEventListener('contextmenu', function (event)
            {
                event.preventDefault();
                menu(event, table, cell);
            });
            //moving a column: drop it on another's header
            cell.addEventListener('dragstart', function (event)
            {
                if (event.target.closest('.capo-resize, input'))
                {
                    event.preventDefault();
                    return;
                }
                event.dataTransfer.setData('text/capo-column', cell.dataset.capoName);
                event.dataTransfer.effectAllowed = 'move';
                table.dataset.capoDragging = cell.dataset.capoName;
            });
            cell.addEventListener('dragend', function ()
            {
                delete table.dataset.capoDragging;
                clearDrop(table);
            });
            cell.addEventListener('dragover', function (event)
            {
                if (!table.dataset.capoDragging || table.dataset.capoDragging === cell.dataset.capoName)
                {
                    return;
                }
                event.preventDefault();
                clearDrop(table);
                cell.classList.add(after(event, cell) ? 'capo-drop-after' : 'capo-drop-before');
            });
            cell.addEventListener('dragleave', function () { cell.classList.remove('capo-drop-after', 'capo-drop-before'); });
            cell.addEventListener('drop', function (event)
            {
                var moving = table.dataset.capoDragging;
                if (!moving || moving === cell.dataset.capoName)
                {
                    return;
                }
                event.preventDefault();
                clearDrop(table);
                var byColumn = names(table);
                var order = columnOrder(table, load(table)).map(function (column) { return byColumn[column]; });
                order.splice(order.indexOf(moving), 1);
                order.splice(order.indexOf(cell.dataset.capoName) + (after(event, cell) ? 1 : 0), 0, moving);
                var state = load(table);
                state.order = order;
                save(table, state);
                apply(table);
                settle();
            });
        });
    }

    function after(event, cell)
    {
        var box = cell.getBoundingClientRect();
        return event.clientX > box.left + box.width / 2;
    }

    function clearDrop(table)
    {
        Array.prototype.forEach.call(headerRow(table).cells, function (cell) { cell.classList.remove('capo-drop-after', 'capo-drop-before'); });
    }

    function resize(event, table, cell)
    {
        event.preventDefault();
        event.stopPropagation();
        //every column keeps the width it has now; this one follows the mouse
        var state = load(table);
        var total = 0;
        Array.prototype.forEach.call(headerRow(table).cells, function (each)
        {
            if (!each.classList.contains('capo-hidden'))
            {
                state.widths[each.dataset.capoName] = each.getBoundingClientRect().width;
                each.style.width = state.widths[each.dataset.capoName] + 'px';
                total += state.widths[each.dataset.capoName];
            }
        });
        table.style.tableLayout = 'fixed';
        table.style.width = total + 'px';
        var startX = event.clientX;
        var startWidth = state.widths[cell.dataset.capoName];
        document.body.classList.add('capo-resizing');
        function move(moved)
        {
            var width = Math.max(30, startWidth + moved.clientX - startX);
            cell.style.width = width + 'px';
            table.style.width = (total - startWidth + width) + 'px';
            state.widths[cell.dataset.capoName] = width;
        }
        function done()
        {
            document.removeEventListener('mousemove', move);
            document.removeEventListener('mouseup', done);
            document.body.classList.remove('capo-resizing');
            save(table, state);
            table.dataset.capoSized = 'yes';
            table.dataset.capoResized = Date.now();
            settle();
        }
        document.addEventListener('mousemove', move);
        document.addEventListener('mouseup', done);
    }

    function menu(event, table, cell)
    {
        closeMenu();
        var state = load(table);
        var box = document.createElement('div');
        box.className = 'capo-table-menu';
        function item(label, action, disabled)
        {
            var line = document.createElement('div');
            line.textContent = label;
            line.className = disabled ? 'disabled' : '';
            if (!disabled)
            {
                line.addEventListener('click', function ()
                {
                    closeMenu();
                    action();
                    save(table, state);
                    apply(table);
                    settle();
                });
            }
            box.appendChild(line);
        }
        var name = cell.dataset.capoName;
        var named = name.charAt(0) !== '#';
        item('Sort ascending', function () { state.sort = { name: name, dir: 'asc' }; }, !named);
        item('Sort descending', function () { state.sort = { name: name, dir: 'desc' }; }, !named);
        item('Original order', function () { delete state.sort; }, !state.sort);
        item('Hide the column' + (named ? ' "' + name + '"' : ''), function () { state.hidden.push(name); });
        state.hidden.forEach(function (hidden)
        {
            item('Show "' + hidden + '"', function () { state.hidden.splice(state.hidden.indexOf(hidden), 1); });
        });
        item('Reset this table (order, widths, sorting, hidden columns)', function ()
        {
            state.order = [];
            state.widths = {};
            state.hidden = [];
            delete state.sort;
        });
        box.style.left = event.pageX + 'px';
        box.style.top = event.pageY + 'px';
        document.body.appendChild(box);
        setTimeout(function () { document.addEventListener('mousedown', closeOutside); }, 0);
    }

    function closeOutside(event)
    {
        if (!event.target.closest('.capo-table-menu'))
        {
            closeMenu();
        }
    }

    function closeMenu()
    {
        document.removeEventListener('mousedown', closeOutside);
        Array.prototype.forEach.call(document.querySelectorAll('.capo-table-menu'), function (box) { box.remove(); });
    }

    // ------------------------------------------------------------ watching the page

    /** what this script changed itself isn't news */
    function settle()
    {
        if (observer)
        {
            observer.takeRecords();
        }
    }

    function run()
    {
        scheduled = false;
        var tables = Array.from(pending);
        pending.clear();
        tables.forEach(function (table)
        {
            try
            {
                apply(table);
            }
            catch (problem)
            {
                if (window.console)
                {
                    console.log('capo-tables: ' + problem);
                }
            }
        });
        settle();
    }

    function note(node)
    {
        if (!node || node.nodeType !== 1)
        {
            if (node && node.parentElement)
            {
                note(node.parentElement);
            }
            return;
        }
        var table = node.closest('table');
        if (table)
        {
            pending.add(table);
            //a table inside a cell is a table too
        }
        if (node.querySelectorAll)
        {
            Array.prototype.forEach.call(node.querySelectorAll('table'), function (inside) { pending.add(inside); });
        }
        if (!scheduled && pending.size)
        {
            scheduled = true;
            requestAnimationFrame(run);
        }
    }

    function start()
    {
        observer = new MutationObserver(function (records)
        {
            records.forEach(function (record)
            {
                note(record.target);
                Array.prototype.forEach.call(record.addedNodes, note);
            });
        });
        observer.observe(document.body, { childList: true, subtree: true, characterData: true });
        note(document.body);
    }

    window.capoTables = { apply: apply };
    if (document.body)
    {
        start();
    }
    else
    {
        document.addEventListener('DOMContentLoaded', start);
    }
})();
