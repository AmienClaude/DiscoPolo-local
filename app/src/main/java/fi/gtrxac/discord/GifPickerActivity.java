package fi.gtrxac.discord;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import com.bumptech.glide.Glide;

import java.net.URLEncoder;
import java.util.ArrayList;

import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;

/** Discord's GIF search. Returns the chosen GIF link in the "url" extra. */
public class GifPickerActivity extends Activity {
    private final ArrayList<String> links = new ArrayList<String>();
    private final ArrayList<String> previews = new ArrayList<String>();
    private BaseAdapter adapter;
    private int latestSearch;

    public void onCreate(Bundle savedInstanceState) {
        Theme.load(this);
        super.onCreate(savedInstanceState);
        setTitle("GIF");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        final EditText query = new EditText(this);
        query.setSingleLine();
        Button go = new Button(this);
        go.setText(android.R.string.search_go);
        bar.addView(query, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(go);
        root.addView(bar);

        final int height = (int) (140 * getResources().getDisplayMetrics().density);
        adapter = new BaseAdapter() {
            public int getCount() { return links.size(); }
            public Object getItem(int i) { return links.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                ImageView image = (ImageView) old;
                if (image == null) {
                    image = new ImageView(GifPickerActivity.this);
                    image.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.FILL_PARENT, height));
                }
                Glide.with(GifPickerActivity.this).load(previews.get(i)).into(image);
                return image;
            }
        };
        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int i, long id) {
                setResult(RESULT_OK, new Intent().putExtra("url", links.get(i)));
                finish();
            }
        });
        root.addView(list);
        setContentView(root);

        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                search(query.getText().toString().trim());
            }
        });
        search("");
    }

    private void search(final String text) {
        final Account account = Accounts.getActive();
        if (account == null) {
            finish();
            return;
        }
        final int search = ++latestSearch;
        new Thread() {
            public void run() {
                try {
                    String route = text.length() == 0
                        ? "/gifs/trending-gifs?media_format=gif"
                        : "/gifs/search?media_format=gif&q=" + URLEncoder.encode(text, "UTF-8");
                    final JSONArray found = (JSONArray) account.fetchJSON(route);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (search != latestSearch) return;
                            links.clear();
                            previews.clear();
                            for (int i = 0; i < found.size() && links.size() < 30; i++) {
                                JSONObject gif = found.getObject(i);
                                String link = gif.getString("url", null);
                                String preview = gif.getString("gif_src",
                                    gif.getString("src", null));
                                if (link == null || preview == null) continue;
                                links.add(link);
                                previews.add(preview);
                            }
                            adapter.notifyDataSetChanged();
                        }
                    });
                }
                catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(GifPickerActivity.this, String.valueOf(e.getMessage()),
                                Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }.start();
    }
}
